package app.aquamorphe.extension.zalo.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import app.aquamorphe.extension.zalo.chat.OnlineStatus;
import app.aquamorphe.extension.zalo.messages.MessagesTab;
import app.aquamorphe.extension.zalo.shared.ZaloEnv;
import app.aquamorphe.extension.zalo.ui.LiquidGlassNavBar;
import app.aquamorphe.extension.zalo.ui.ZaloUi;

/** Renders the AquaMorphe settings toggles directly inline inside Zalo's Settings screen. */
public final class AquaMorpheSettingsPage {
    private static final String TAG = "AquaMorpheSettingsPage";

    private AquaMorpheSettingsPage() { }

    static final int FEATURE_REACTION = 1;
    static final int FEATURE_READ_RECEIPTS = 1 << 1;
    static final int FEATURE_ONLINE_STATUS = 1 << 2;
    static final int FEATURE_CONVERSATION_PROTECTION = 1 << 3;
    static final int FEATURE_RECALLED_MESSAGES = 1 << 4;
    static final int FEATURE_FEED_ADS = 1 << 5;
    static final int FEATURE_MESSAGE_ADS = 1 << 6;
    static final int FEATURE_VIDEO_ADS = 1 << 7;
    static final int FEATURE_LIQUID_GLASS_NAV_BAR = 1 << 8;
    static final int FEATURE_ORIGINAL_PHOTOS = 1 << 9;

    static void attach(View root, View anchor, int feature) {
        try {
            attachInternal(root, anchor, feature);
        } catch (Throwable failure) {
            Log.e(TAG, "Failed to attach AquaMorphe settings", failure);
        }
    }

    private static void attachInternal(View root, View anchor, int feature) {
        if (root == null || anchor == null || !(anchor.getParent() instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) anchor.getParent();
        Context context = anchor.getContext();
        for (int index = 0; index < parent.getChildCount(); index++) {
            Object tag = parent.getChildAt(index).getTag();
            if (tag instanceof InlineState) {
                InlineState state = (InlineState) tag;
                if ((state.features & feature) == 0) {
                    state.features |= feature;
                    populate(context, state);
                }
                return;
            }
        }

        boolean darkMode = ZaloUi.isDarkMode(context, anchor);
        int titleId = context.getResources().getIdentifier("list_title", "id", context.getPackageName());
        View title = titleId == 0 ? null : anchor.findViewById(titleId);
        TextView nativeTitle = title instanceof TextView ? (TextView) title : null;
        int dividerId = context.getResources().getIdentifier("list_divider", "id", context.getPackageName());
        View anchorDivider = dividerId == 0 ? null : anchor.findViewById(dividerId);

        int insertIndex = parent.indexOfChild(anchor) + 1;
        boolean needsBottomSpacer = hasFollowingRow(parent, insertIndex);

        LinearLayout section = new LinearLayout(context);
        section.setOrientation(LinearLayout.VERTICAL);
        section.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        InlineState state = new InlineState(feature, section, darkMode, nativeTitle, anchorDivider, needsBottomSpacer);
        section.setTag(state);
        parent.addView(section, insertIndex);
        populate(context, state);
    }

    private static boolean hasFollowingRow(ViewGroup parent, int startIndex) {
        for (int index = startIndex; index < parent.getChildCount(); index++) {
            View sibling = parent.getChildAt(index);
            if (sibling.getVisibility() == View.GONE) continue;
            return sibling instanceof ViewGroup;
        }
        return false;
    }

    private static final class InlineState {
        private int features;
        private final LinearLayout section;
        private final boolean darkMode;
        private final TextView nativeTitle;
        private final View anchorDivider;
        private final boolean needsBottomSpacer;

        private InlineState(int features, LinearLayout section, boolean darkMode, TextView nativeTitle,
                            View anchorDivider, boolean needsBottomSpacer) {
            this.features = features;
            this.section = section;
            this.darkMode = darkMode;
            this.nativeTitle = nativeTitle;
            this.anchorDivider = anchorDivider;
            this.needsBottomSpacer = needsBottomSpacer;
        }
    }

    private static void populate(Context context, InlineState state) {
        LinearLayout list = state.section;
        list.removeAllViews();

        int features = state.features;
        boolean onlineVisible = (features & FEATURE_ONLINE_STATUS) != 0 && OnlineStatus.isOnlinePatchAvailable();
        boolean hasOtherFeatures = (features & ~FEATURE_ONLINE_STATUS) != 0;
        if (!onlineVisible && !hasOtherFeatures) {
            list.setVisibility(View.GONE);
            return;
        }

        list.setVisibility(View.VISIBLE);
        if (state.anchorDivider != null) {
            state.anchorDivider.post(() -> state.anchorDivider.setVisibility(View.GONE));
        }

        boolean darkMode = state.darkMode;
        TextView nativeTitle = state.nativeTitle;
        boolean vietnamese = ZaloEnv.isVietnamese(context);
        SharedPreferences prefs = AquaMorphePrefs.of(context);

        ZaloUi.addGroup(list, context, vietnamese ? "Cài đặt AquaMorphe" : "AquaMorphe Settings", darkMode);

        if (onlineVisible) {
            String onlineLabel = vietnamese ? "Ẩn trạng thái hoạt động" : "Hide activity status";
            ZaloUi.toggleRow(
                list, context, onlineLabel, "user_status",
                prefs.getBoolean(AquaMorphePrefs.HIDE_ONLINE_STATUS, AquaMorphePrefs.DEFAULT_HIDE_ONLINE_STATUS),
                darkMode, nativeTitle,
                (button, checked) -> {
                    if (prefs.getBoolean(AquaMorphePrefs.HIDE_ONLINE_STATUS, AquaMorphePrefs.DEFAULT_HIDE_ONLINE_STATUS) == checked) {
                        return;
                    }
                    boolean originalSharing = OnlineStatus.originalOnlineSharing();
                    boolean hasSavedSharing = prefs.contains(AquaMorphePrefs.SAVED_ONLINE_SHARING);
                    boolean savedSharing = hasSavedSharing
                        ? prefs.getBoolean(AquaMorphePrefs.SAVED_ONLINE_SHARING, true) : originalSharing;
                    prefs.edit().putBoolean(AquaMorphePrefs.HIDE_ONLINE_STATUS, checked).apply();
                    try {
                        if (checked) {
                            if (!hasSavedSharing) {
                                prefs.edit().putBoolean(AquaMorphePrefs.SAVED_ONLINE_SHARING, originalSharing).apply();
                            }
                            OnlineStatus.applyOriginalOnlineSharing(false);
                        } else {
                            OnlineStatus.applyOriginalOnlineSharing(savedSharing);
                            prefs.edit().remove(AquaMorphePrefs.SAVED_ONLINE_SHARING).apply();
                        }
                        OnlineStatus.publishOnlineState(103);
                    } catch (LinkageError | RuntimeException failure) {
                        Log.e(TAG, "Online status toggle failed, reverted", failure);
                        try {
                            OnlineStatus.applyOriginalOnlineSharing(originalSharing);
                        } catch (LinkageError | RuntimeException ignored) {
                            // Best effort revert.
                        }
                        prefs.edit().putBoolean(AquaMorphePrefs.HIDE_ONLINE_STATUS, !checked).apply();
                        button.setChecked(!checked);
                        Toast.makeText(
                            context,
                            vietnamese ? "Không thể cập nhật trạng thái kết nối" : "Unable to update connection status",
                            Toast.LENGTH_SHORT
                        ).show();
                    }
                }
            );
        }

        if ((features & FEATURE_REACTION) != 0) {
            String reactionLabel = vietnamese ? "Mở khóa biểu tượng cảm xúc" : "Unlock reaction icons";
            ZaloUi.toggleRow(
                list, context, reactionLabel, "face_smile",
                prefs.getBoolean(AquaMorphePrefs.REACTION, AquaMorphePrefs.DEFAULT_REACTION),
                darkMode, nativeTitle,
                (button, checked) -> prefs.edit().putBoolean(AquaMorphePrefs.REACTION, checked).apply()
            );
        }

        if ((features & FEATURE_READ_RECEIPTS) != 0) {
            String readLabel = vietnamese ? "Ẩn trạng thái đã xem" : "Hide read receipts";
            String markAsReadLabel = vietnamese ? "Hiện nút Đánh dấu đã xem" : "Show Mark as read button";
            LinearLayout readGroup = ZaloUi.linkedRows(list, context, darkMode);
            View[] markAsReadItem = { null };
            boolean hideRead = prefs.getBoolean(AquaMorphePrefs.HIDE_READ_RECEIPTS, AquaMorphePrefs.DEFAULT_HIDE_READ_RECEIPTS);
            ZaloUi.toggleRow(
                readGroup, context, readLabel, "read_message", hideRead, darkMode, nativeTitle,
                (button, checked) -> {
                    prefs.edit().putBoolean(AquaMorphePrefs.HIDE_READ_RECEIPTS, checked).apply();
                    if (markAsReadItem[0] != null) ZaloUi.setChildRowVisible(list, markAsReadItem[0], checked, true);
                }
            );
            markAsReadItem[0] = ZaloUi.toggleRow(
                readGroup, context, markAsReadLabel, "bubble_multiselect",
                prefs.getBoolean(AquaMorphePrefs.SHOW_MARK_AS_READ_BUTTON, AquaMorphePrefs.DEFAULT_SHOW_MARK_AS_READ_BUTTON),
                darkMode, nativeTitle,
                (button, checked) -> prefs.edit().putBoolean(AquaMorphePrefs.SHOW_MARK_AS_READ_BUTTON, checked).apply()
            );
            markAsReadItem[0].setVisibility(hideRead ? View.VISIBLE : View.GONE);
        }

        if ((features & FEATURE_CONVERSATION_PROTECTION) != 0) {
            String protectionLabel = vietnamese ? "Gỡ giới hạn hội thoại được bảo vệ" : "Bypass conversation protection";
            ZaloUi.toggleRow(
                list, context, protectionLabel, "shield",
                prefs.getBoolean(
                    AquaMorphePrefs.BYPASS_CONVERSATION_PROTECTION,
                    AquaMorphePrefs.DEFAULT_BYPASS_CONVERSATION_PROTECTION
                ),
                darkMode, nativeTitle,
                (button, checked) -> prefs.edit().putBoolean(AquaMorphePrefs.BYPASS_CONVERSATION_PROTECTION, checked).apply()
            );
        }

        if ((features & FEATURE_RECALLED_MESSAGES) != 0) {
            String recalledLabel = vietnamese ? "Giữ tin nhắn đã thu hồi" : "Keep recalled messages";
            ZaloUi.toggleRow(
                list, context, recalledLabel, "recall",
                prefs.getBoolean(AquaMorphePrefs.KEEP_RECALLED_MESSAGES, AquaMorphePrefs.DEFAULT_KEEP_RECALLED_MESSAGES),
                darkMode, nativeTitle,
                (button, checked) -> prefs.edit().putBoolean(AquaMorphePrefs.KEEP_RECALLED_MESSAGES, checked).apply()
            );
        }

        if ((features & FEATURE_FEED_ADS) != 0) {
            String feedAdsLabel = vietnamese ? "Ẩn quảng cáo Bảng tin" : "Hide feed ads";
            ZaloUi.toggleRow(
                list, context, feedAdsLabel, "new_feed",
                prefs.getBoolean(AquaMorphePrefs.HIDE_FEED_ADS, AquaMorphePrefs.DEFAULT_HIDE_FEED_ADS),
                darkMode, nativeTitle,
                (button, checked) -> prefs.edit().putBoolean(AquaMorphePrefs.HIDE_FEED_ADS, checked).apply()
            );
        }

        if ((features & FEATURE_VIDEO_ADS) != 0) {
            String videoAdsLabel = vietnamese ? "Ẩn quảng cáo Zalo Video" : "Hide Zalo Video ads";
            ZaloUi.toggleRow(
                list, context, videoAdsLabel, "video",
                prefs.getBoolean(AquaMorphePrefs.HIDE_ZALO_VIDEO_ADS, AquaMorphePrefs.DEFAULT_HIDE_ZALO_VIDEO_ADS),
                darkMode, nativeTitle,
                (button, checked) -> prefs.edit().putBoolean(AquaMorphePrefs.HIDE_ZALO_VIDEO_ADS, checked).apply()
            );
        }

        if ((features & FEATURE_MESSAGE_ADS) != 0) {
            String messageAdsLabel = vietnamese ? "Ẩn quảng cáo trong Tin nhắn" : "Hide ads in Messages";
            ZaloUi.toggleRow(
                list, context, messageAdsLabel, "chat_block",
                prefs.getBoolean(AquaMorphePrefs.HIDE_MESSAGE_ADS, AquaMorphePrefs.DEFAULT_HIDE_MESSAGE_ADS),
                darkMode, nativeTitle,
                (button, checked) -> {
                    prefs.edit().putBoolean(AquaMorphePrefs.HIDE_MESSAGE_ADS, checked).apply();
                    MessagesTab.refreshList();
                }
            );
        }

        if ((features & FEATURE_ORIGINAL_PHOTOS) != 0) {
            String originalPhotosLabel = vietnamese ? "Mở khóa gửi ảnh chất lượng gốc" : "Unlock original quality photos";
            ZaloUi.toggleRow(
                list, context, originalPhotosLabel, "photo",
                prefs.getBoolean(
                    AquaMorphePrefs.UNLOCK_ORIGINAL_PHOTOS,
                    AquaMorphePrefs.DEFAULT_UNLOCK_ORIGINAL_PHOTOS
                ),
                darkMode, nativeTitle,
                (button, checked) -> prefs.edit().putBoolean(AquaMorphePrefs.UNLOCK_ORIGINAL_PHOTOS, checked).apply()
            );
        }

        if ((features & FEATURE_LIQUID_GLASS_NAV_BAR) != 0) {
            String liquidGlassLabel = vietnamese ? "Thanh điều hướng kính lỏng" : "Liquid Glass navigation bar";
            ZaloUi.toggleRow(
                list, context, liquidGlassLabel, "magic_stick",
                prefs.getBoolean(AquaMorphePrefs.LIQUID_GLASS_NAV_BAR, AquaMorphePrefs.DEFAULT_LIQUID_GLASS_NAV_BAR),
                darkMode, nativeTitle,
                (button, checked) -> {
                    prefs.edit().putBoolean(AquaMorphePrefs.LIQUID_GLASS_NAV_BAR, checked).apply();
                    LiquidGlassNavBar.refreshAll();
                }
            );
        }

        if (state.needsBottomSpacer) {
            ZaloUi.addSectionSpacer(list, context, darkMode);
        }
        ZaloUi.trimGroupDividers(list);
    }
}
