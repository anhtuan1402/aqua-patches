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

    private static WeakReference<View> surface = new WeakReference<>(null);
    private static final int[] position = new int[2];

    public static android.graphics.drawable.Icon icon() {
        return StickerMark.icon();
    }

    public static void keyboard(View view) {
        if (surface.get() != view) surface = new WeakReference<>(view);
    }

    public static void touchBounds(InputMethodService.Insets insets) {
        View tray = active.get();
        if (tray == null || !tray.isShown() || tray.getWidth() <= 0 || tray.getHeight() <= 0) return;
        if (insets.touchableInsets == InputMethodService.Insets.TOUCHABLE_INSETS_REGION) {
            tray.getLocationInWindow(position);
            insets.touchableRegion.op(position[0], position[1], position[0] + tray.getWidth(),
                    position[1] + tray.getHeight(), android.graphics.Region.Op.UNION);
        }
    }

    private static void open() {
        InputMethodService ime = current.get();
        if (ime == null || !allowed(ime) || ime.getWindow() == null) return;
        Window window = ime.getWindow().getWindow();
        if (window == null || !(window.getDecorView() instanceof FrameLayout)) return;
        FrameLayout root = (FrameLayout) window.getDecorView();
        root.postOnAnimation(() -> {
            View keys = surface.get();
            if (current.get() != ime || !allowed(ime) || keys == null || !keys.isShown()
                    || keys.getRootView() != root || keys.getHeight() <= 0 || keys.getWidth() <= 0) return;
            showTray(ime, root, keys);
        });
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

    private static void showTray(InputMethodService ime, FrameLayout root, View keys) {
        closeTray();
        StickerTray tray = new StickerTray(ime, StickerPanel::closeTray,
                () -> ime.startActivity(new Intent(ime, StickerActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)),
                file -> insert(ime, file, StickerPanel::closeTray));
        // Use a direct child of the IME decor so Gboard's gesture handlers never
        // intercept the grid. Keep layout independent of the underlying key rows.
        tray.setElevation(StickerTray.dp(ime, 12));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(keys.getWidth(), keys.getHeight(),
                Gravity.TOP | Gravity.LEFT);
        ViewTreeObserver.OnGlobalLayoutListener align = () -> {
            if (!keys.isShown() || keys.getRootView() != root || !tray.isAttachedToWindow()) {
                if (active.get() == tray) closeTray();
                return;
            }
            keys.getLocationInWindow(position);
            int left = position[0] - root.getPaddingLeft();
            int top = position[1] - root.getPaddingTop();
            if (params.leftMargin == left && params.topMargin == top &&
                    params.width == keys.getWidth() && params.height == keys.getHeight()) return;
            params.leftMargin = left;
            params.topMargin = top;
            params.width = keys.getWidth();
            params.height = keys.getHeight();
            tray.setLayoutParams(params);
        };
        tray.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {
                root.getViewTreeObserver().addOnGlobalLayoutListener(align);
            }
            public void onViewDetachedFromWindow(View v) {
                if (root.getViewTreeObserver().isAlive())
                    root.getViewTreeObserver().removeOnGlobalLayoutListener(align);
            }
        });
        keys.getLocationInWindow(position);
        params.leftMargin = position[0] - root.getPaddingLeft();
        params.topMargin = position[1] - root.getPaddingTop();
        active = new WeakReference<>(tray);
        root.addView(tray, params);
    }

    static void refresh() {
        View tray = active.get();
        if (tray instanceof StickerTray) ((StickerTray) tray).refresh();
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
