package app.aquamorphe.extension.zalo.chat;

import android.content.Context;

import app.aquamorphe.extension.zalo.settings.AquaMorphePrefs;

/** Simple on/off chat options read by the chat patches. */
@SuppressWarnings("unused")
public final class ChatOptions {
    private ChatOptions() { }

    public static boolean isReactionEnabled(Context context) {
        return AquaMorphePrefs.bool(context, AquaMorphePrefs.REACTION, AquaMorphePrefs.DEFAULT_REACTION);
    }

    public static boolean isReadReceiptsHidden(Context context) {
        return AquaMorphePrefs.bool(context, AquaMorphePrefs.HIDE_READ_RECEIPTS, AquaMorphePrefs.DEFAULT_HIDE_READ_RECEIPTS);
    }

    public static boolean isMarkAsReadButtonShown(Context context) {
        return AquaMorphePrefs.bool(context, AquaMorphePrefs.SHOW_MARK_AS_READ_BUTTON, AquaMorphePrefs.DEFAULT_SHOW_MARK_AS_READ_BUTTON);
    }

    public static boolean isConversationProtectionBypassed(Context context) {
        return AquaMorphePrefs.bool(
            context,
            AquaMorphePrefs.BYPASS_CONVERSATION_PROTECTION,
            AquaMorphePrefs.DEFAULT_BYPASS_CONVERSATION_PROTECTION
        );
    }

    public static boolean isOriginalPhotosUnlocked(Context context) {
        return AquaMorphePrefs.bool(
            context,
            AquaMorphePrefs.UNLOCK_ORIGINAL_PHOTOS,
            AquaMorphePrefs.DEFAULT_UNLOCK_ORIGINAL_PHOTOS
        );
    }
}
