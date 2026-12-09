package app.zeplao.extension.zalo.settings;

import android.view.View;

/**
 * Entry points that add Zeplao settings toggles inline inside Zalo's settings screen.
 * Each patch calls the attach method for its feature; the inline section renders whatever was attached.
 */
@SuppressWarnings("unused")
public final class ZeplaoSettings {
    private ZeplaoSettings() { }

    public static void attachOnlineStatus(View root, View anchor) {
        ZeplaoSettingsPage.attach(root, anchor, ZeplaoSettingsPage.FEATURE_ONLINE_STATUS);
    }

    public static void attachReaction(View root, View anchor) {
        ZeplaoSettingsPage.attach(root, anchor, ZeplaoSettingsPage.FEATURE_REACTION);
    }

    public static void attachReadReceipts(View root, View anchor) {
        ZeplaoSettingsPage.attach(root, anchor, ZeplaoSettingsPage.FEATURE_READ_RECEIPTS);
    }

    public static void attachConversationProtection(View root, View anchor) {
        ZeplaoSettingsPage.attach(root, anchor, ZeplaoSettingsPage.FEATURE_CONVERSATION_PROTECTION);
    }

    public static void attachRecalledMessages(View root, View anchor) {
        ZeplaoSettingsPage.attach(root, anchor, ZeplaoSettingsPage.FEATURE_RECALLED_MESSAGES);
    }

    public static void attachFeedAds(View root, View anchor) {
        ZeplaoSettingsPage.attach(root, anchor, ZeplaoSettingsPage.FEATURE_FEED_ADS);
    }

    public static void attachMessageAds(View root, View anchor) {
        ZeplaoSettingsPage.attach(root, anchor, ZeplaoSettingsPage.FEATURE_MESSAGE_ADS);
    }

    public static void attachVideoAds(View root, View anchor) {
        ZeplaoSettingsPage.attach(root, anchor, ZeplaoSettingsPage.FEATURE_VIDEO_ADS);
    }
}
