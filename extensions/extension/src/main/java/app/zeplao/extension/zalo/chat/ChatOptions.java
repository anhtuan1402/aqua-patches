package app.zeplao.extension.zalo.chat;

import android.content.Context;

import app.zeplao.extension.zalo.settings.ZeplaoPrefs;

/** Simple on/off chat options read by the chat patches. */
@SuppressWarnings("unused")
public final class ChatOptions {
    private ChatOptions() { }

    public static boolean isReactionEnabled(Context context) {
        return ZeplaoPrefs.bool(context, ZeplaoPrefs.REACTION, ZeplaoPrefs.DEFAULT_REACTION);
    }

    public static boolean isReadReceiptsHidden(Context context) {
        return ZeplaoPrefs.bool(context, ZeplaoPrefs.HIDE_READ_RECEIPTS, ZeplaoPrefs.DEFAULT_HIDE_READ_RECEIPTS);
    }

    public static boolean isMarkAsReadButtonShown(Context context) {
        return ZeplaoPrefs.bool(context, ZeplaoPrefs.SHOW_MARK_AS_READ_BUTTON, ZeplaoPrefs.DEFAULT_SHOW_MARK_AS_READ_BUTTON);
    }

    public static boolean isConversationProtectionBypassed(Context context) {
        return ZeplaoPrefs.bool(
            context,
            ZeplaoPrefs.BYPASS_CONVERSATION_PROTECTION,
            ZeplaoPrefs.DEFAULT_BYPASS_CONVERSATION_PROTECTION
        );
    }
}
