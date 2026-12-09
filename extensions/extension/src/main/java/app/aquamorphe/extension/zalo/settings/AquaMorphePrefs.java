package app.aquamorphe.extension.zalo.settings;

import android.content.Context;
import android.content.SharedPreferences;

/** Shared-preference file, keys and defaults backing every AquaMorphe option. */
public final class AquaMorphePrefs {
    private AquaMorphePrefs() { }

    private static final String NAME = "aquamorphe_settings";

    public static final String REACTION = "unlock_icon_react";
    public static final String HIDE_READ_RECEIPTS = "hide_read_receipts";
    public static final String SHOW_MARK_AS_READ_BUTTON = "show_mark_as_read_button";
    public static final String BYPASS_CONVERSATION_PROTECTION = "bypass_conversation_protection";
    public static final String HIDE_MESSAGE_ADS = "hide_message_ads";
    public static final String HIDE_FEED_ADS = "hide_feed_ads";
    public static final String HIDE_ZALO_VIDEO_ADS = "hide_zalo_video_ads";
    public static final String KEEP_RECALLED_MESSAGES = "keep_recalled_messages";
    public static final String HIDE_ONLINE_STATUS = "hide_online_status";
    public static final String LIQUID_GLASS_NAV_BAR = "liquid_glass_nav_bar";
    public static final String UNLOCK_ORIGINAL_PHOTOS = "unlock_original_photos";
    static final String SAVED_ONLINE_SHARING = "saved_online_sharing";

    public static final boolean DEFAULT_REACTION = true;
    public static final boolean DEFAULT_HIDE_READ_RECEIPTS = true;
    public static final boolean DEFAULT_SHOW_MARK_AS_READ_BUTTON = true;
    public static final boolean DEFAULT_BYPASS_CONVERSATION_PROTECTION = true;
    public static final boolean DEFAULT_KEEP_RECALLED_MESSAGES = true;
    public static final boolean DEFAULT_HIDE_FEED_ADS = true;
    public static final boolean DEFAULT_HIDE_MESSAGE_ADS = true;
    public static final boolean DEFAULT_HIDE_ZALO_VIDEO_ADS = true;
    // Online status toggle syncs server-side sharing preference when turned on in AquaMorphe Settings.
    public static final boolean DEFAULT_HIDE_ONLINE_STATUS = false;
    public static final boolean DEFAULT_LIQUID_GLASS_NAV_BAR = true;
    public static final boolean DEFAULT_UNLOCK_ORIGINAL_PHOTOS = true;

    public static SharedPreferences of(Context context) {
        return context.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    /** Reads a boolean option; a missing context means the option is treated as off. */
    public static boolean bool(Context context, String key, boolean fallback) {
        return context != null && of(context).getBoolean(key, fallback);
    }
}
