package app.aquamorphe.extension.zalo.settings;

import android.view.View;

/**
 * Entry points that add AquaMorphe settings toggles inline inside Zalo's settings screen.
 * Each patch calls the attach method for its feature; the inline section renders whatever was attached.
 */
@SuppressWarnings("unused")
public final class AquaMorpheSettings {
    private AquaMorpheSettings() { }

    public static void attachOnlineStatus(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_ONLINE_STATUS);
    }

    public static void attachReaction(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_REACTION);
    }

    public static void attachReadReceipts(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_READ_RECEIPTS);
    }

    public static void attachConversationProtection(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_CONVERSATION_PROTECTION);
    }

    public static void attachRecalledMessages(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_RECALLED_MESSAGES);
    }

    public static void attachFeedAds(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_FEED_ADS);
    }

    public static void attachMessageAds(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_MESSAGE_ADS);
    }

    public static void attachVideoAds(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_VIDEO_ADS);
    }

    public static void attachLiquidGlassNavBar(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_LIQUID_GLASS_NAV_BAR);
    }

    public static void attachOriginalPhotos(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_ORIGINAL_PHOTOS);
    }

    public static void attachTypingIndicator(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_TYPING_INDICATOR);
    }

    public static void attachCallConfirmation(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_CALL_CONFIRMATION);
    }

    public static void attachHideTabs(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_HIDE_TABS);
    }

    public static void attachDisableUpdatePopups(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_DISABLE_UPDATE_POPUPS);
    }

    public static void attachPatchUpdates(View root, View anchor) {
        AquaMorpheSettingsPage.attach(root, anchor, AquaMorpheSettingsPage.FEATURE_PATCH_UPDATES);
    }
}
