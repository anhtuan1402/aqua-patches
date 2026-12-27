package dev.coloros17.gboard.extension.stickers;

import android.content.*;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.net.Uri;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.File;
import java.lang.ref.WeakReference;
import static dev.coloros17.gboard.extension.stickers.StickerTray.dp;

/** Hooks run on the IME main thread. Do not retain the service between input sessions. */
public final class StickerPanel {
    private static WeakReference<View> active = new WeakReference<>(null);
    private static long generation;

    public static void detach(InputMethodService ime) {
        generation++;
        View previous = active.get();
        if (previous != null && previous.getParent() instanceof ViewGroup) {
            ((ViewGroup) previous.getParent()).removeView(previous);
        }
        active.clear();
    }

    public static void attach(InputMethodService ime) {
        detach(ime);
        long session = generation;
        StickerStore.MAIN.post(() -> {
            if (session != generation || !allowed(ime) || ime.getWindow() == null) return;
            Window window = ime.getWindow().getWindow();
            if (window == null) return;
            FrameLayout frame = findFrame(window.getDecorView());
            if (frame != null) showHandle(ime, frame);
        });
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

    private static void showHandle(InputMethodService ime, FrameLayout frame) {
        SharedPreferences prefs = ime.getSharedPreferences("aqua_stickers", Context.MODE_PRIVATE);
        int size = dp(ime, 34);
        TextView handle = new TextView(ime);
        handle.setText("☺︎");
        handle.setTextSize(22);
        handle.setTextColor(0xff11212a);
        handle.setGravity(Gravity.CENTER);
        handle.setContentDescription("Aqua Stickers");
        GradientDrawable circle = new GradientDrawable();
        circle.setColor(0xea83e5ef);
        circle.setShape(GradientDrawable.OVAL);
        handle.setBackground(circle);
        handle.setOnClickListener(v -> showTray(ime, frame));
        handle.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, start;
            boolean dragging;
            @Override public boolean onTouch(View v, MotionEvent event) {
                float dx = event.getRawX() - downX;
                int range = Math.max(0, frame.getWidth() - size);
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        start = v.getX();
                        dragging = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.hypot(dx, event.getRawY() - downY) > ViewConfiguration.get(ime).getScaledTouchSlop())
                            dragging = true;
                        if (dragging) v.setX(Math.max(0, Math.min(range, start + dx)));
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!dragging) v.performClick();
                        else if (range > 0) prefs.edit().putFloat("position", v.getX() / range).apply();
                        return true;
                    default: return true;
                }
            }
        });
        handle.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                v.setX(Math.max(0, frame.getWidth() - size) * prefs.getFloat("position", 0.93f)));
        frame.addView(handle, new FrameLayout.LayoutParams(size, size, Gravity.LEFT | Gravity.TOP));
        active = new WeakReference<>(handle);
    }

    private static void showTray(InputMethodService ime, FrameLayout frame) {
        detach(ime);
        if (!allowed(ime)) return;
        Runnable close = () -> {
            detach(ime);
            showHandle(ime, frame);
        };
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
