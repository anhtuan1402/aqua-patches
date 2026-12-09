package app.aquamorphe.extension.zalo.chat;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Method;

import app.aquamorphe.extension.zalo.shared.ZaloEnv;
import app.aquamorphe.extension.zalo.ui.ZaloUi;

/**
 * Intercepts voice, video, and group call taps in ChatView's header bar and asks the user
 * to confirm before placing the call.
 */
@SuppressWarnings("unused")
public final class CallConfirmation {
    private static final String TAG = "AquaMorpheCallConfirm";

    private static volatile boolean bypassing;

    private CallConfirmation() { }

    // Populated by ConfirmBeforeCallingPatch with ChatView's obfuscated header-action dispatcher.
    private static String dispatchMethodName() {
        return "";
    }

    /**
     * Returns true if the tap was intercepted to display a confirmation dialog; false to proceed.
     */
    public static boolean interceptChatHeaderClick(Object chatView, Object buttonEnum) {
        if (bypassing || chatView == null || !(buttonEnum instanceof Enum<?>)) return false;
        String actionName = ((Enum<?>) buttonEnum).name();
        final boolean isVoice = "BTN_VOICE_CALL".equals(actionName);
        final boolean isVideo = "BTN_VIDEO_CALL".equals(actionName);
        final boolean isGroup = "BTN_GROUP_CALL".equals(actionName);
        if (!isVoice && !isVideo && !isGroup) return false;

        try {
            Context context = resolveContext(chatView);
            if (!ChatOptions.isCallConfirmationEnabled(context)) return false;

            Activity activity = ZaloEnv.activityOf(context);
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;

            String methodName = dispatchMethodName();
            if (methodName.isEmpty()) return false;

            Method dispatcher = findDispatcher(chatView.getClass(), methodName, buttonEnum.getClass());
            if (dispatcher == null) return false;

            showConfirmDialog(activity, isVideo, isGroup, () -> {
                bypassing = true;
                try {
                    dispatcher.invoke(chatView, buttonEnum);
                } catch (Throwable failure) {
                    Log.e(TAG, "Failed to resume confirmed call", failure);
                } finally {
                    bypassing = false;
                }
            });
            return true;
        } catch (Throwable failure) {
            Log.e(TAG, "Call confirmation failed, allowing call", failure);
            return false;
        }
    }

    private static Context resolveContext(Object chatView) {
        try {
            Object ctx = chatView.getClass().getMethod("getContext").invoke(chatView);
            if (ctx instanceof Context) return (Context) ctx;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Fall back to app context below.
        }
        return ZaloEnv.appContext();
    }

    private static Method findDispatcher(Class<?> owner, String methodName, Class<?> paramType) {
        Class<?> current = owner;
        while (current != null && current != Object.class) {
            try {
                Method method = current.getDeclaredMethod(methodName, paramType);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    private static void showConfirmDialog(Activity activity, boolean isVideo, boolean isGroup, Runnable onConfirm) {
        boolean darkMode = ZaloUi.isDarkMode(activity);
        boolean vietnamese = ZaloEnv.isVietnamese(activity);

        String title;
        String message;
        if (isGroup) {
            title = vietnamese ? "Xác nhận gọi nhóm" : "Confirm group call";
            message = vietnamese
                ? "Bạn có chắc chắn muốn bắt đầu cuộc gọi nhóm không?"
                : "Are you sure you want to start a group call?";
        } else if (isVideo) {
            title = vietnamese ? "Xác nhận gọi video" : "Confirm video call";
            message = vietnamese
                ? "Bạn có chắc chắn muốn thực hiện cuộc gọi video không?"
                : "Are you sure you want to place a video call?";
        } else {
            title = vietnamese ? "Xác nhận gọi thoại" : "Confirm voice call";
            message = vietnamese
                ? "Bạn có chắc chắn muốn thực hiện cuộc gọi thoại không?"
                : "Are you sure you want to place a voice call?";
        }

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);

        int bgColor = darkMode ? 0xFF1F2124 : 0xFFFFFFFF;
        int primaryText = darkMode ? 0xFFF2F4F7 : 0xFF1A1D21;
        int secondaryText = darkMode ? 0xFFB0B5BC : 0xFF5E6670;
        int cancelBg = darkMode ? 0xFF2D3136 : 0xFFF1F3F6;
        int accentBlue = darkMode ? 0xFF3D8BFF : 0xFF0068FF;

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(
            ZaloUi.dp(activity, 22),
            ZaloUi.dp(activity, 22),
            ZaloUi.dp(activity, 22),
            ZaloUi.dp(activity, 18)
        );
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(bgColor);
        cardBg.setCornerRadius(ZaloUi.dp(activity, 18));
        card.setBackground(cardBg);

        TextView titleView = ZaloUi.label(activity, title, darkMode);
        titleView.setTextColor(primaryText);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        titleView.setTypeface(titleView.getTypeface(), Typeface.BOLD);
        card.addView(titleView);

        TextView messageView = ZaloUi.label(activity, message, darkMode);
        messageView.setTextColor(secondaryText);
        messageView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msgLp.topMargin = ZaloUi.dp(activity, 10);
        msgLp.bottomMargin = ZaloUi.dp(activity, 22);
        card.addView(messageView, msgLp);

        LinearLayout buttons = new LinearLayout(activity);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);

        TextView cancelBtn = buildDialogButton(
            activity,
            vietnamese ? "Hủy" : "Cancel",
            cancelBg,
            primaryText
        );
        cancelBtn.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
            0, ZaloUi.dp(activity, 44), 1f);
        cancelLp.rightMargin = ZaloUi.dp(activity, 10);
        buttons.addView(cancelBtn, cancelLp);

        TextView confirmBtn = buildDialogButton(
            activity,
            vietnamese ? "Gọi ngay" : "Call",
            accentBlue,
            Color.WHITE
        );
        confirmBtn.setOnClickListener(v -> {
            dialog.dismiss();
            onConfirm.run();
        });
        LinearLayout.LayoutParams confirmLp = new LinearLayout.LayoutParams(
            0, ZaloUi.dp(activity, 44), 1f);
        buttons.addView(confirmBtn, confirmLp);

        card.addView(buttons, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(card);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.86f);
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private static TextView buildDialogButton(Context context, String text, int fillColor, int textColor) {
        TextView btn = new TextView(context);
        btn.setText(text);
        btn.setTextColor(textColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        bg.setCornerRadius(ZaloUi.dp(context, 12));
        btn.setBackground(bg);
        return btn;
    }
}
