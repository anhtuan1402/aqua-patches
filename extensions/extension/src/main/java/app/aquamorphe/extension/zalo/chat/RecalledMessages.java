package app.aquamorphe.extension.zalo.chat;

import android.content.Context;
import android.util.Base64;
import android.util.Log;
import android.view.View;

import org.json.JSONArray;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.WeakHashMap;

import app.aquamorphe.extension.zalo.settings.AquaMorphePrefs;
import app.aquamorphe.extension.zalo.shared.ZaloEnv;

/** Keeps incoming recalled messages visible and labels them in the chat footer. */
@SuppressWarnings("unused")
public final class RecalledMessages {
    private static final String TAG = "AquaMorpheRecalled";

    private RecalledMessages() { }

    private static final Object RECALL_LOCK = new Object();
    private static final WeakHashMap<View, Boolean> RECALL_ROWS = new WeakHashMap<>();

    private static String recallAccount;
    private static Set<String> recalledMessages = new HashSet<>();

    public static boolean shouldKeepIncomingRecall(String senderId, int eventType) {
        Context context = ZaloEnv.appContext();
        boolean enabled = isRecalledMessagesKept(context);
        String account = ZaloEnv.currentAccount();
        boolean incoming = account != null && !account.isEmpty()
            && senderId != null && !senderId.isEmpty() && !account.equals(senderId);
        return enabled && incoming;
    }

    public static void traceDeleteBatch(Object message, boolean deferred) {
        // Diagnostic hook point kept for parity with bytecode patch.
    }

    private static String recallDigest(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(digest, Base64.NO_WRAP | Base64.URL_SAFE);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static Set<String> recallKeys(Object messageId) {
        Set<String> keys = new HashSet<>();
        if (messageId == null) return keys;
        try {
            String clientId = (String) messageId.getClass().getField("a").get(messageId);
            String globalId = (String) messageId.getClass().getField("b").get(messageId);
            String ownerId = (String) messageId.getClass().getField("c").get(messageId);
            if (ownerId == null || ownerId.isEmpty()) return keys;
            if (clientId != null && !clientId.isEmpty() && !"0".equals(clientId)) {
                keys.add(recallDigest(new JSONArray().put(ownerId).put("client").put(clientId).toString()));
            }
            if (globalId != null && !globalId.isEmpty() && !"0".equals(globalId)) {
                keys.add(recallDigest(new JSONArray().put(ownerId).put("global").put(globalId).toString()));
            }
            return keys;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            Log.w(TAG, "Recall keys unavailable", failure);
            return keys;
        }
    }

    private static String loadRecallAccount(Context context) {
        String account = ZaloEnv.currentAccount();
        if (account == null || account.isEmpty()) return null;
        String key = "recalled_ids_" + recallDigest(account);
        if (!key.equals(recallAccount)) {
            recalledMessages = new HashSet<>(AquaMorphePrefs.of(context)
                .getStringSet(key, Collections.emptySet()));
            recallAccount = key;
        }
        return key;
    }

    public static void markIncomingRecall(Object messageId) {
        Context context = ZaloEnv.appContext();
        if (messageId == null || context == null) return;
        Set<String> keys = recallKeys(messageId);
        if (keys.isEmpty()) return;
        ArrayList<View> rows;
        synchronized (RECALL_LOCK) {
            String accountKey = loadRecallAccount(context);
            if (accountKey == null) return;
            if (!recalledMessages.addAll(keys)) return;
            AquaMorphePrefs.of(context).edit()
                .putStringSet(accountKey, new HashSet<>(recalledMessages)).apply();
            rows = new ArrayList<>(RECALL_ROWS.keySet());
        }
        for (View row : rows) {
            row.post(() -> refreshRecallRow(row));
        }
    }

    public static boolean isIncomingRecall(Object message) {
        Context context = ZaloEnv.appContext();
        if (context == null || message == null) return false;
        try {
            Set<String> keys = recallKeys(message.getClass().getField("b").get(message));
            synchronized (RECALL_LOCK) {
                if (keys.isEmpty() || loadRecallAccount(context) == null) return false;
                for (String key : keys) {
                    if (recalledMessages.contains(key)) return true;
                }
                return false;
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            Log.w(TAG, "Recall lookup failed", failure);
            return false;
        }
    }

    public static boolean hasRecallLabel(Object row) {
        try {
            return row != null && isIncomingRecall(row.getClass().getMethod("getMessage").invoke(row));
        } catch (ReflectiveOperationException | RuntimeException failure) {
            Log.w(TAG, "Recall label check failed", failure);
            return false;
        }
    }

    public static String formatRecallTime(View row, String original) {
        if (!hasRecallLabel(row)) return original;
        String label = recalledLabel(row.getContext());
        return original == null || original.isEmpty() ? label : original + " - " + label;
    }

    public static void trackRecallRow(View row) {
        if (row == null) return;
        synchronized (RECALL_LOCK) {
            RECALL_ROWS.put(row, Boolean.TRUE);
        }
    }

    private static void refreshRecallRow(View row) {
        if (!row.isAttachedToWindow() || !hasRecallLabel(row)) return;
        try {
            Class<?> base = Class.forName("com.zing.zalo.ui.chat.chatrow.ChatRow");
            Object message = base.getMethod("getMessage").invoke(row);
            Object binding = base.getField("j").get(row);
            if (message == null || binding == null) return;
            Method bind = null;
            for (Method candidate : base.getMethods()) {
                Class<?>[] types = candidate.getParameterTypes();
                if (candidate.getName().equals("p2") && types.length == 2
                    && types[0].isInstance(message) && types[1].isInstance(binding)) {
                    bind = candidate;
                    break;
                }
            }
            if (bind == null) throw new NoSuchMethodException("p2");
            bind.invoke(row, message, binding);
            row.requestLayout();
            row.invalidate();
        } catch (ReflectiveOperationException | RuntimeException failure) {
            Log.w(TAG, "Row refresh unavailable", failure);
        }
    }

    public static String recalledLabel(Context context) {
        return ZaloEnv.isVietnamese(context) ? "Đã thu hồi" : "Recalled";
    }

    public static boolean isRecalledMessagesKept(Context context) {
        return AquaMorphePrefs.bool(context, AquaMorphePrefs.KEEP_RECALLED_MESSAGES, AquaMorphePrefs.DEFAULT_KEEP_RECALLED_MESSAGES);
    }
}
