package app.aqua.extension.messenger.chat;

import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import app.aqua.extension.messenger.settings.MessengerPrefs;
import app.aqua.extension.messenger.shared.MessengerEnv;

/**
 * Caches message content as Messenger loads threads and receives push notifications, then
 * restores original content on unsent/recalled messages with a clear recalled header when enabled
 * in Aqua Settings.
 *
 * Obfuscated MSYS list method names and message-builder class/field names are resolved dynamically
 * at patch time and baked into the stub methods below.
 */
@SuppressWarnings("unused")
public final class MessengerRecalledMessages {
    private static final String TAG = "AquaMsgRecalled";
    private static final String CACHE_FILE = "aqua_messenger_recalled_v1.bin";
    private static final int CACHE_MAGIC = 0x41515243; // "AQRC"
    private static final int MAX_ENTRIES = 4000;
    private static final int MAX_TEXT_LEN = 2000;

    private static final Object CACHE_LOCK = new Object();
    private static final LinkedHashMap<String, String> CACHE = new LinkedHashMap<>(256, 0.75f, true);
    private static volatile boolean loaded;
    private static final AtomicBoolean saveScheduled = new AtomicBoolean(false);
    private static final ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "aqua-msg-recalled-io");
        t.setDaemon(true);
        return t;
    });

    private static final ConcurrentHashMap<Class<?>, ListMethods> LIST_METHODS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, AttachMethods> ATTACH_METHODS = new ConcurrentHashMap<>();

    private static volatile boolean textBuilderResolved;
    private static volatile Constructor<?> textBuilderCtor;
    private static volatile Field textBuilderTextField;

    private static volatile boolean tombstoneResolved;
    private static volatile Class<?> tombstoneClass;
    private static volatile Field tombstoneTextField;

    private MessengerRecalledMessages() { }

    // --- Baked stubs (replaced at patch time by MessengerKeepRecalledMessagesPatch) ---
    private static String msgIdMethodName() { return ""; }
    private static String textMethodName() { return ""; }
    private static String unsentMethodName() { return ""; }
    private static String placeholderMethodName() { return ""; }
    private static String stickerMethodName() { return ""; }
    private static String attachTypeMethodName() { return ""; }
    private static String attachTitleMethodName() { return ""; }
    private static String textBuilderClassName() { return ""; }
    private static String textBuilderFieldName() { return ""; }
    private static String tombstoneBuilderClassName() { return ""; }
    private static String tombstoneTextFieldName() { return ""; }

    public static boolean isEnabled() {
        return MessengerPrefs.bool(
            MessengerPrefs.KEEP_RECALLED_MESSAGES,
            MessengerPrefs.DEFAULT_KEEP_RECALLED_MESSAGES
        );
    }

    /**
     * Hooked inside Messenger's row-builder orchestrator right after a message builder is created
     * and before sender/timestamp/messageId metadata is populated on it.
     */
    public static Object processRow(Object msgList, int index, Object attachments, Object builder) {
        if (msgList == null || builder == null) return builder;
        try {
            ensureLoaded();
            ListMethods lm = listMethods(msgList.getClass());
            if (lm.id == null || lm.unsent == null) return builder;

            String msgId = invokeString(lm.id, msgList, index);
            if (msgId == null || msgId.isEmpty()) return builder;

            boolean unsent = invokeBool(lm.unsent, msgList, index);
            if (!unsent) {
                boolean placeholder = lm.placeholder != null && invokeBool(lm.placeholder, msgList, index);
                if (!placeholder) {
                    String captured = captureContent(msgList, index, attachments, lm);
                    if (captured != null && !captured.isEmpty()) {
                        putCache(msgId, captured);
                    }
                }
                return builder;
            }

            if (!isEnabled()) return builder;

            String saved = getCache(msgId);
            if (saved == null || saved.isEmpty()) return builder;

            Context ctx = MessengerEnv.appContext();
            boolean vi = ctx != null && MessengerEnv.isVietnamese(ctx);

            Object restored = buildRestoredTextBuilder(saved, vi);
            if (restored != null) {
                return restored;
            }
            // Fallback: edit the tombstone text field in-place.
            applyTombstoneFallback(builder, saved, vi);
            return builder;
        } catch (Throwable failure) {
            Log.w(TAG, "processRow failed", failure);
            return builder;
        }
    }

    /**
     * Hooked on notification-engine conversion of MSGOpenPathRenderedNotification so incoming
     * messages are cached even before the user opens the conversation.
     */
    public static void onNotification(Object notification) {
        if (notification == null) return;
        try {
            ensureLoaded();
            Class<?> cls = notification.getClass();
            Object unsentObj = invokeNoArg(cls, notification, "getIsUnsent");
            if (Boolean.TRUE.equals(unsentObj)) return;

            String msgId = asNonEmptyString(invokeNoArg(cls, notification, "getMessageId"));
            String text = asNonEmptyString(invokeNoArg(cls, notification, "getRenderedEngineMessage"));
            if (text == null) {
                text = asNonEmptyString(invokeNoArg(cls, notification, "getEngineMessage"));
            }
            if (text == null) {
                Object sticker = invokeNoArg(cls, notification, "getStickerId");
                if (sticker != null) {
                    text = "[Sticker]";
                } else {
                    Object attType = invokeNoArg(cls, notification, "getAttachmentType");
                    if (attType instanceof Number) {
                        text = describeAttachmentType(((Number) attType).intValue(), null);
                    }
                }
            }
            if (msgId != null && text != null) {
                putCache(msgId, text);
            }

            // Also capture any bundled unread messages from the same notification.
            Object unreadObj = invokeNoArg(cls, notification, "getUnreadMessages");
            if (unreadObj instanceof List<?>) {
                for (Object item : (List<?>) unreadObj) {
                    if (item == null) continue;
                    Class<?> ic = item.getClass();
                    String id = asNonEmptyString(invokeNoArg(ic, item, "getMessageId"));
                    String body = asNonEmptyString(invokeNoArg(ic, item, "getText"));
                    if (id != null && body != null) {
                        putCache(id, body);
                    }
                }
            }
        } catch (Throwable ignored) {
            // Never disrupt notifications.
        }
    }

    private static String captureContent(Object msgList, int index, Object attachments, ListMethods lm) {
        String text = lm.text != null ? invokeString(lm.text, msgList, index) : null;
        if (text != null) {
            text = text.trim();
            if (!text.isEmpty()) return text;
        }
        if (lm.sticker != null) {
            Object sticker = invokeIntArg(lm.sticker, msgList, index);
            if (sticker != null) return "[Sticker]";
        }
        if (attachments != null) {
            AttachMethods am = attachMethods(attachments.getClass());
            if (am.count != null) {
                Object countObj = invokeNoArg(am.count, attachments);
                int count = countObj instanceof Number ? ((Number) countObj).intValue() : 0;
                if (count > 0) {
                    int type = am.type != null ? invokeInt(am.type, attachments, 0) : -1;
                    String title = am.title != null ? invokeString(am.title, attachments, 0) : null;
                    String summary = describeAttachmentType(type, title);
                    if (count > 1 && summary != null) {
                        summary = summary + " (×" + count + ")";
                    }
                    return summary;
                }
            }
        }
        return null;
    }

    private static String describeAttachmentType(int type, String title) {
        Context ctx = MessengerEnv.appContext();
        boolean vi = ctx != null && MessengerEnv.isVietnamese(ctx);
        String label;
        switch (type) {
            case 2:
                label = vi ? "[Hình ảnh]" : "[Photo]";
                break;
            case 3:
                label = "[GIF]";
                break;
            case 4:
                label = "[Video]";
                break;
            case 5:
                label = vi ? "[Tin nhắn thoại]" : "[Voice message]";
                break;
            case 6:
                label = vi ? "[Tệp đính kèm]" : "[File]";
                break;
            case 7:
                label = vi ? "[Chia sẻ / Liên kết]" : "[Shared link]";
                break;
            case 1:
                label = "[Sticker]";
                break;
            default:
                label = vi ? "[Tệp phương tiện]" : "[Media]";
                break;
        }
        if (title != null) {
            String trimmed = title.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("{")) {
                return label + " " + trimmed;
            }
        }
        return label;
    }

    private static Object buildRestoredTextBuilder(String savedText, boolean vi) {
        resolveTextBuilder();
        if (textBuilderCtor == null || textBuilderTextField == null) return null;
        try {
            Object builder = textBuilderCtor.newInstance();
            SpannableStringBuilder sb = new SpannableStringBuilder();
            String badge = vi ? "↩ Đã thu hồi\n" : "↩ Recalled\n";
            sb.append(badge);
            sb.setSpan(new StyleSpan(Typeface.ITALIC), 0, badge.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new RelativeSizeSpan(0.82f), 0, badge.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.append(savedText);
            textBuilderTextField.set(builder, sb);
            return builder;
        } catch (Throwable failure) {
            Log.w(TAG, "Unable to instantiate text message builder", failure);
            return null;
        }
    }

    private static void applyTombstoneFallback(Object builder, String savedText, boolean vi) {
        resolveTombstone();
        if (tombstoneClass == null || tombstoneTextField == null) return;
        if (!tombstoneClass.isInstance(builder)) return;
        try {
            Object orig = tombstoneTextField.get(builder);
            String prefix = orig instanceof String && !((String) orig).isEmpty()
                ? (String) orig
                : (vi ? "Tin nhắn đã thu hồi" : "Unsent message");
            tombstoneTextField.set(builder, prefix + "\n↩ " + savedText);
        } catch (Throwable ignored) {
        }
    }

    private static void resolveTextBuilder() {
        if (textBuilderResolved) return;
        synchronized (MessengerRecalledMessages.class) {
            if (textBuilderResolved) return;
            textBuilderResolved = true;
            String clsName = textBuilderClassName();
            String fieldName = textBuilderFieldName();
            if (clsName == null || clsName.isEmpty() || fieldName == null || fieldName.isEmpty()) return;
            try {
                Class<?> cls = Class.forName(clsName);
                Constructor<?> ctor = cls.getDeclaredConstructor();
                ctor.setAccessible(true);
                Field f = cls.getDeclaredField(fieldName);
                f.setAccessible(true);
                textBuilderCtor = ctor;
                textBuilderTextField = f;
            } catch (Throwable failure) {
                Log.w(TAG, "Failed to resolve text builder " + clsName + "#" + fieldName, failure);
            }
        }
    }

    private static void resolveTombstone() {
        if (tombstoneResolved) return;
        synchronized (MessengerRecalledMessages.class) {
            if (tombstoneResolved) return;
            tombstoneResolved = true;
            String clsName = tombstoneBuilderClassName();
            String fieldName = tombstoneTextFieldName();
            if (clsName == null || clsName.isEmpty() || fieldName == null || fieldName.isEmpty()) return;
            try {
                Class<?> cls = Class.forName(clsName);
                Field f = cls.getDeclaredField(fieldName);
                f.setAccessible(true);
                tombstoneClass = cls;
                tombstoneTextField = f;
            } catch (Throwable ignored) {
            }
        }
    }

    // --- Cache persistence ---

    private static void putCache(String msgId, String content) {
        if (msgId == null || msgId.isEmpty() || content == null || content.isEmpty()) return;
        String clipped = content.length() > MAX_TEXT_LEN ? content.substring(0, MAX_TEXT_LEN) : content;
        boolean changed;
        synchronized (CACHE_LOCK) {
            String prev = CACHE.get(msgId);
            if (clipped.equals(prev)) return;
            // Don't overwrite rich text with a generic media placeholder if already cached.
            if (prev != null && !prev.startsWith("[") && clipped.startsWith("[")) return;
            CACHE.put(msgId, clipped);
            while (CACHE.size() > MAX_ENTRIES) {
                Iterator<String> it = CACHE.keySet().iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
            changed = true;
        }
        if (changed) scheduleSave();
    }

    private static String getCache(String msgId) {
        synchronized (CACHE_LOCK) {
            return CACHE.get(msgId);
        }
    }

    private static void ensureLoaded() {
        if (loaded) return;
        synchronized (CACHE_LOCK) {
            if (loaded) return;
            loaded = true;
            Context ctx = MessengerEnv.appContext();
            if (ctx == null) return;
            File file = new File(ctx.getFilesDir(), CACHE_FILE);
            if (!file.isFile()) return;
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
                int magic = in.readInt();
                if (magic != CACHE_MAGIC) return;
                int count = in.readInt();
                if (count < 0 || count > MAX_ENTRIES * 2) return;
                for (int i = 0; i < count; i++) {
                    String k = in.readUTF();
                    String v = in.readUTF();
                    if (!k.isEmpty() && !v.isEmpty()) {
                        CACHE.put(k, v);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void scheduleSave() {
        if (!saveScheduled.compareAndSet(false, true)) return;
        try {
            IO.schedule(() -> {
                saveScheduled.set(false);
                flushCacheToDisk();
            }, 1500L, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
            saveScheduled.set(false);
        }
    }

    private static void flushCacheToDisk() {
        Context ctx = MessengerEnv.appContext();
        if (ctx == null) return;
        Map<String, String> snapshot;
        synchronized (CACHE_LOCK) {
            if (CACHE.isEmpty()) return;
            snapshot = new LinkedHashMap<>(CACHE);
        }
        File target = new File(ctx.getFilesDir(), CACHE_FILE);
        File tmp = new File(ctx.getFilesDir(), CACHE_FILE + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            out.writeInt(CACHE_MAGIC);
            out.writeInt(snapshot.size());
            for (Map.Entry<String, String> e : snapshot.entrySet()) {
                out.writeUTF(e.getKey());
                out.writeUTF(e.getValue());
            }
            out.flush();
        } catch (Throwable ignored) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(target);
    }

    // --- Reflection helpers ---

    private static ListMethods listMethods(Class<?> cls) {
        ListMethods cached = LIST_METHODS.get(cls);
        if (cached != null) return cached;
        ListMethods resolved = new ListMethods(
            findIntMethod(cls, msgIdMethodName()),
            findIntMethod(cls, textMethodName()),
            findIntMethod(cls, unsentMethodName()),
            findIntMethod(cls, placeholderMethodName()),
            findIntMethod(cls, stickerMethodName())
        );
        LIST_METHODS.put(cls, resolved);
        return resolved;
    }

    private static AttachMethods attachMethods(Class<?> cls) {
        AttachMethods cached = ATTACH_METHODS.get(cls);
        if (cached != null) return cached;
        Method count = null;
        try {
            count = cls.getMethod("getCount");
            count.setAccessible(true);
        } catch (Throwable ignored) {
        }
        AttachMethods resolved = new AttachMethods(
            count,
            findIntMethod(cls, attachTypeMethodName()),
            findIntMethod(cls, attachTitleMethodName())
        );
        ATTACH_METHODS.put(cls, resolved);
        return resolved;
    }

    private static Method findIntMethod(Class<?> cls, String name) {
        if (name == null || name.isEmpty()) return null;
        try {
            Method m = cls.getMethod(name, int.class);
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeIntArg(Method m, Object target, int index) {
        if (m == null) return null;
        try {
            return m.invoke(target, index);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String invokeString(Method m, Object target, int index) {
        Object res = invokeIntArg(m, target, index);
        return res instanceof String ? (String) res : null;
    }

    private static boolean invokeBool(Method m, Object target, int index) {
        Object res = invokeIntArg(m, target, index);
        return res instanceof Boolean && (Boolean) res;
    }

    private static int invokeInt(Method m, Object target, int index) {
        Object res = invokeIntArg(m, target, index);
        return res instanceof Number ? ((Number) res).intValue() : -1;
    }

    private static Object invokeNoArg(Method m, Object target) {
        if (m == null) return null;
        try {
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeNoArg(Class<?> cls, Object target, String name) {
        try {
            Method m = cls.getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String asNonEmptyString(Object obj) {
        if (!(obj instanceof String)) return null;
        String s = ((String) obj).trim();
        return s.isEmpty() ? null : s;
    }

    private static final class ListMethods {
        final Method id;
        final Method text;
        final Method unsent;
        final Method placeholder;
        final Method sticker;

        ListMethods(Method id, Method text, Method unsent, Method placeholder, Method sticker) {
            this.id = id;
            this.text = text;
            this.unsent = unsent;
            this.placeholder = placeholder;
            this.sticker = sticker;
        }
    }

    private static final class AttachMethods {
        final Method count;
        final Method type;
        final Method title;

        AttachMethods(Method count, Method type, Method title) {
            this.count = count;
            this.type = type;
            this.title = title;
        }
    }
}
