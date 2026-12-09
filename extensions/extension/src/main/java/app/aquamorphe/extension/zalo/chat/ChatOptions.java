package app.aquamorphe.extension.zalo.chat;

import android.content.Context;

import app.aquamorphe.extension.zalo.settings.AquaMorphePrefs;
import app.aquamorphe.extension.zalo.shared.ZaloEnv;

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

    public static boolean isTypingIndicatorHidden() {
        return AquaMorphePrefs.bool(
            ZaloEnv.appContext(),
            AquaMorphePrefs.HIDE_TYPING_INDICATOR,
            AquaMorphePrefs.DEFAULT_HIDE_TYPING_INDICATOR
        );
    }

    public static boolean isCallConfirmationEnabled(Context context) {
        Context resolved = context != null ? context : ZaloEnv.appContext();
        return AquaMorphePrefs.bool(
            resolved,
            AquaMorphePrefs.CONFIRM_BEFORE_CALLING,
            AquaMorphePrefs.DEFAULT_CONFIRM_BEFORE_CALLING
        );
    }
}
