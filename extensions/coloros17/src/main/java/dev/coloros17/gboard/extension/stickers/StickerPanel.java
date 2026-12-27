package dev.coloros17.gboard.extension.stickers;

import android.content.*;
import android.inputmethodservice.InputMethodService;
import android.net.Uri;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.File;
import java.lang.ref.WeakReference;

/** Hooks run on the IME main thread. Do not retain the service between input sessions. */
public final class StickerPanel {
    private static WeakReference<View> active = new WeakReference<>(null);
    private static WeakReference<InputMethodService> current = new WeakReference<>(null);

    public static String id() { return "aqua_personal_stickers"; }

    public static String[] includeInOrder(String[] original) {
        for (String item : original) if (id().equals(item)) return original;
        String[] result = java.util.Arrays.copyOf(original, original.length + 1);
        result[original.length] = id();
        return result;
    }

    public static Runnable action() { return StickerPanel::open; }

    private static void open() {
        InputMethodService ime = current.get();
        if (ime == null || !allowed(ime) || ime.getWindow() == null) return;
        Window window = ime.getWindow().getWindow();
        if (window == null) return;
        FrameLayout frame = findFrame(window.getDecorView());
        if (frame != null) showTray(ime, frame);
    }

    public static void attach(InputMethodService ime) {
        closeTray();
        current = new WeakReference<>(ime);
    }

    public static void detach(InputMethodService ime) {
        if (current.get() != ime) return;
        current.clear();
        closeTray();
    }

    private static void closeTray() {
        View previous = active.get();
        if (previous != null && previous.getParent() instanceof ViewGroup) {
            ((ViewGroup) previous.getParent()).removeView(previous);
        }
        active.clear();
    }

    private static boolean allowed(InputMethodService ime) {
        EditorInfo info = ime.getCurrentInputEditorInfo();
        if (info == null || info.inputType == InputType.TYPE_NULL ||
                ime.getSystemService(android.app.KeyguardManager.class).isDeviceLocked()) return false;
        int type = info.inputType & InputType.TYPE_MASK_CLASS;
        int variation = info.inputType & InputType.TYPE_MASK_VARIATION;
        if (type == InputType.TYPE_CLASS_NUMBER) return variation != InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        return type != InputType.TYPE_CLASS_TEXT || (variation != InputType.TYPE_TEXT_VARIATION_PASSWORD
                && variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                && variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD);
    }

    private static FrameLayout findFrame(View view) {
        if ("com.google.android.libraries.inputmethod.inputview.InputView".equals(view.getClass().getName())
                && view.getParent() instanceof FrameLayout) return (FrameLayout) view.getParent();
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                FrameLayout found = findFrame(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void showTray(InputMethodService ime, FrameLayout frame) {
        closeTray();
        Runnable close = StickerPanel::closeTray;
        StickerTray tray = new StickerTray(ime, false, close,
                () -> ime.startActivity(new Intent(ime, StickerActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)),
                file -> insert(ime, file, close));
        frame.addView(tray, new FrameLayout.LayoutParams(-1, -1));
        active = new WeakReference<>(tray);
    }

    private static void insert(InputMethodService ime, File file, Runnable close) {
        if (!allowed(ime)) return;
        EditorInfo editor = ime.getCurrentInputEditorInfo();
        InputConnection connection = ime.getCurrentInputConnection();
        Uri uri = StickerProvider.uri(ime, file);
        if (connection != null && editor.contentMimeTypes != null) {
            for (String mime : editor.contentMimeTypes) {
                if (!ClipDescription.compareMimeTypes("image/png", mime)) continue;
                InputContentInfo content = new InputContentInfo(uri,
                        new ClipDescription("Sticker", new String[]{"image/png"}), null);
                try {
                    if (connection.commitContent(content, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)) {
                        close.run();
                        return;
                    }
                } catch (RuntimeException ignored) {
                    // The editor may disappear or reject the permission. Offer explicit sharing below.
                }
                break;
            }
        }
        Intent send = new Intent(Intent.ACTION_SEND).setType("image/png")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            ime.startActivity(Intent.createChooser(send, "Aqua Stickers").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException ignored) {
            Toast.makeText(ime, "PNG sharing unavailable", Toast.LENGTH_SHORT).show();
        }
    }
}
