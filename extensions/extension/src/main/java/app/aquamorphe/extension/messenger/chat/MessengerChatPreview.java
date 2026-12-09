package app.aquamorphe.extension.messenger.chat;

import android.content.Context;
import android.util.DisplayMetrics;

import app.aquamorphe.extension.messenger.settings.MessengerPrefs;

/**
 * Controls Inbox long-press chat preview unlocking and larger chat preview dimensions.
 * Both toggles are read dynamically on every long press.
 */
@SuppressWarnings("unused")
public final class MessengerChatPreview {
    private MessengerChatPreview() { }

    public static boolean previewOnLongPressEnabled() {
        return MessengerPrefs.bool(
            MessengerPrefs.PREVIEW_CHAT_ON_LONG_PRESS,
            MessengerPrefs.DEFAULT_PREVIEW_CHAT_ON_LONG_PRESS
        );
    }

    public static boolean biggerPreviewEnabled() {
        return MessengerPrefs.bool(
            MessengerPrefs.BIGGER_CHAT_PREVIEW,
            MessengerPrefs.DEFAULT_BIGGER_CHAT_PREVIEW
        );
    }

    /** Forces MobileConfig chat-preview gates on when the feature is enabled. */
    public static boolean overridePreviewGate(boolean original) {
        if (previewOnLongPressEnabled()) return true;
        return original;
    }

    /** Expands InboxThreadPreviewDialogFragment width when Bigger Chat Preview is enabled. */
    public static int adjustWidth(Context context, int originalWidth) {
        if (!biggerPreviewEnabled() || context == null) return originalWidth;
        try {
            DisplayMetrics dm = context.getResources().getDisplayMetrics();
            int sideMarginPx = Math.round(14f * dm.density);
            int target = dm.widthPixels - sideMarginPx;
            return Math.max(originalWidth, target);
        } catch (Throwable ignored) {
            return originalWidth;
        }
    }

    /** Expands InboxThreadPreviewDialogFragment message viewport height. */
    public static int adjustPreviewHeight(Context context, int originalHeight) {
        if (!biggerPreviewEnabled() || context == null) return originalHeight;
        try {
            DisplayMetrics dm = context.getResources().getDisplayMetrics();
            int target = Math.round(dm.heightPixels * 0.66f);
            return Math.max(originalHeight, target);
        } catch (Throwable ignored) {
            return originalHeight;
        }
    }

    /** Expands InboxThreadPreviewDialogFragment max container height so action menu still fits. */
    public static int adjustMaxHeight(Context context, int originalMaxHeight) {
        if (!biggerPreviewEnabled() || context == null) return originalMaxHeight;
        try {
            DisplayMetrics dm = context.getResources().getDisplayMetrics();
            int target = Math.round(dm.heightPixels * 0.94f);
            return Math.max(originalMaxHeight, target);
        } catch (Throwable ignored) {
            return originalMaxHeight;
        }
    }
}
