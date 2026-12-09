package app.aqua.extension.zalo.chat;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Method;

import app.aqua.extension.zalo.shared.ZaloEnv;
import app.aqua.extension.zalo.ui.ZaloUi;

/**
 * Intercepts voice, video, and group call taps in ChatView's header bar and asks the user
 * to confirm before placing the call using a native Zalo-styled dialog.
 */
@SuppressWarnings("unused")
public final class CallConfirmation {
    private static final String TAG = "AquaCallConfirm";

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
        String confirmText;
        if (isGroup) {
            title = vietnamese ? "Gọi nhóm" : "Group call";
            message = vietnamese
                ? "Bạn có muốn bắt đầu cuộc gọi nhóm này không?"
                : "Do you want to start this group call?";
            confirmText = vietnamese ? "Gọi nhóm" : "Call";
        } else if (isVideo) {
            title = vietnamese ? "Gọi video" : "Video call";
            message = vietnamese
                ? "Bạn có muốn thực hiện cuộc gọi video này không?"
                : "Do you want to start this video call?";
            confirmText = vietnamese ? "Gọi video" : "Call";
        } else {
            title = vietnamese ? "Gọi thoại" : "Voice call";
            message = vietnamese
                ? "Bạn có muốn thực hiện cuộc gọi thoại này không?"
                : "Do you want to start this voice call?";
            confirmText = vietnamese ? "Gọi" : "Call";
        }

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);

        int bgColor = darkMode ? 0xFF222428 : 0xFFFFFFFF;
        int primaryText = darkMode ? 0xFFF2F4F7 : 0xFF141415;
        int secondaryText = darkMode ? 0xFFA4ACB6 : 0xFF5E6670;
        int dividerColor = darkMode ? 0xFF32353B : 0xFFE6E8EC;
        int accentBlue = darkMode ? 0xFF3D8BFF : 0xFF0068FF;
        int cancelText = darkMode ? 0xFFD6DAE0 : 0xFF141415;
        int rippleColor = darkMode ? 0x22FFFFFF : 0x14000000;
        float radius = ZaloUi.dp(activity, 16);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(bgColor);
        cardBg.setCornerRadius(radius);
        card.setBackground(cardBg);
        card.setElevation(ZaloUi.dp(activity, 10));

        // Zalo native dialog header & message area
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(
            ZaloUi.dp(activity, 20),
            ZaloUi.dp(activity, 20),
            ZaloUi.dp(activity, 20),
            ZaloUi.dp(activity, 18)
        );

        TextView titleView = ZaloUi.label(activity, title, darkMode);
        titleView.setTextColor(primaryText);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        content.addView(titleView);

        TextView messageView = ZaloUi.label(activity, message, darkMode);
        messageView.setTextColor(secondaryText);
        messageView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        messageView.setLineSpacing(ZaloUi.dp(activity, 2), 1.0f);
        LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msgLp.topMargin = ZaloUi.dp(activity, 8);
        content.addView(messageView, msgLp);

        card.addView(content, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Hairline horizontal divider matching Zalo's native alert dialogs
        int hairline = Math.max(1, Math.round(activity.getResources().getDisplayMetrics().density * 0.5f));
        View hDivider = new View(activity);
        hDivider.setBackgroundColor(dividerColor);
        card.addView(hDivider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, hairline));

        // Split 2-button bottom bar: [ Hủy | Gọi ]
        LinearLayout buttons = new LinearLayout(activity);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        int btnHeight = ZaloUi.dp(activity, 48);

        TextView cancelBtn = buildSplitActionButton(
            vietnamese ? "Hủy" : "Cancel",
            cancelText,
            Typeface.create("sans-serif-medium", Typeface.NORMAL),
            rippleColor,
            new float[]{0f, 0f, 0f, 0f, 0f, 0f, radius, radius},
            activity
        );
        cancelBtn.setOnClickListener(v -> dialog.dismiss());
        buttons.addView(cancelBtn, new LinearLayout.LayoutParams(0, btnHeight, 1f));

        View vDivider = new View(activity);
        vDivider.setBackgroundColor(dividerColor);
        buttons.addView(vDivider, new LinearLayout.LayoutParams(hairline, btnHeight));

        TextView confirmBtn = buildSplitActionButton(
            confirmText,
            accentBlue,
            Typeface.create("sans-serif-medium", Typeface.BOLD),
            rippleColor,
            new float[]{0f, 0f, 0f, 0f, radius, radius, 0f, 0f},
            activity
        );
        confirmBtn.setOnClickListener(v -> {
            dialog.dismiss();
            onConfirm.run();
        });
        buttons.addView(confirmBtn, new LinearLayout.LayoutParams(0, btnHeight, 1f));

        card.addView(buttons, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, btnHeight));

        dialog.setContentView(card);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setWindowAnimations(android.R.style.Animation_Dialog);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.48f);
            int width = Math.min(
                (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.82f),
                ZaloUi.dp(activity, 316)
            );
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private static TextView buildSplitActionButton(
        String text,
        int textColor,
        Typeface typeface,
        int rippleColor,
        float[] cornerRadii,
        Context context
    ) {
        TextView btn = new TextView(context);
        btn.setText(text);
        btn.setTextColor(textColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        btn.setTypeface(typeface);
        btn.setGravity(Gravity.CENTER);
        btn.setClickable(true);
        btn.setFocusable(true);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadii(cornerRadii);
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask));
        return btn;
    }
}
