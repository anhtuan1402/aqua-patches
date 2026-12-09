package app.aqua.extension.messenger.chat;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;

import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.WeakHashMap;

import app.aqua.extension.messenger.settings.MessengerPrefs;
import app.aqua.extension.messenger.shared.MessengerEnv;
import app.aqua.extension.messenger.shared.MessengerUi;

/**
 * Controls Messenger long-press chat preview unlocking (including E2EE and Message Requests),
 * bigger preview dimensions, and iPhone-style Peek & Pop aesthetics (live blurred backdrop,
 * tactile haptic feedback, 24dp rounded floating card, frosted action pill, and spring animations).
 */
@SuppressWarnings("unused")
public final class MessengerChatPreview {
    private static final String TAG = "AquaMsgPreview";
    private static final int BLUR_OVERLAY_TAG = 0x7E5A7301;
    private static final int STYLED_MENU_TAG = 0x7E5A7302;

    private static final WeakHashMap<Object, WeakReference<View>> ROOT_VIEWS = new WeakHashMap<>();
    private static final WeakHashMap<Object, WeakReference<View>> BLURRED_TARGETS = new WeakHashMap<>();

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

    /**
     * Overrides Messenger's preview eligibility check (which returns null when allowed, or a
     * non-null disallow reason enum when blocked). Unlocks Message Requests ("tin nhắn chờ"),
     * Spam, Restricted, Disappearing, and AI threads so long-press preview works everywhere.
     */
    public static Object overrideDisallowedReason(Object reason) {
        if (reason == null || !previewOnLongPressEnabled()) return reason;
        try {
            String name = (reason instanceof Enum<?>)
                ? ((Enum<?>) reason).name().toUpperCase(Locale.US)
                : String.valueOf(reason).toUpperCase(Locale.US);
            if ("MESSAGE_REQUEST_OR_SPAM".equals(name)
                || "RESTRICTED".equals(name)
                || "DISAPPEARING_MESSAGES".equals(name)
                || "AI_THREAD".equals(name)
                || "UNSUPPORTED_THREAD_TYPE".equals(name)) {
                return null;
            }
        } catch (Throwable ignored) {
            // Preserve original decision on unexpected objects.
        }
        return reason;
    }

    /** Expands InboxThreadPreviewDialogFragment width when Bigger Chat Preview is enabled. */
    public static int adjustWidth(Context context, int originalWidth) {
        if (context == null) return originalWidth;
        try {
            DisplayMetrics dm = context.getResources().getDisplayMetrics();
            if (biggerPreviewEnabled()) {
                int sideMarginPx = Math.round(20f * dm.density);
                int target = dm.widthPixels - sideMarginPx;
                return Math.max(originalWidth, target);
            }
            // Even without Bigger Preview, match iPhone's crisp ~92% card width.
            int iosTarget = Math.round(dm.widthPixels * 0.92f);
            return Math.max(originalWidth, iosTarget);
        } catch (Throwable ignored) {
            return originalWidth;
        }
    }

    /** Expands InboxThreadPreviewDialogFragment message viewport height. */
    public static int adjustPreviewHeight(Context context, int originalHeight) {
        if (context == null) return originalHeight;
        try {
            DisplayMetrics dm = context.getResources().getDisplayMetrics();
            float ratio = biggerPreviewEnabled() ? 0.62f : 0.54f;
            int target = Math.round(dm.heightPixels * ratio);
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

    /**
     * Called right before InboxThreadPreviewDialogFragment.onCreateView returns its root view.
     * Upgrades card corners to 24dp iOS Peek geometry, styles the scrim & action menu pill,
     * and watches for lazily attached action menus.
     */
    public static void onPreviewViewCreated(Object fragment, View rootView) {
        if (fragment == null || !(rootView instanceof ViewGroup)) return;
        try {
            ROOT_VIEWS.put(fragment, new WeakReference<>(rootView));
            ViewGroup root = (ViewGroup) rootView;
            Context ctx = root.getContext();
            boolean dark = MessengerEnv.isDarkMode(ctx);

            // Child 0 = dim scrim, Child 1 = vertical LinearLayout (child 0 = previewCard, child 1 = actionMenu).
            if (root.getChildCount() >= 1) {
                View scrim = root.getChildAt(0);
                if (scrim != null) {
                    scrim.setBackgroundColor(dark ? 0x6B000000 : 0x42000000);
                }
            }

            ViewGroup container = findPreviewContainer(root);
            if (container != null) {
                container.setClipChildren(false);
                container.setClipToPadding(false);

                if (container.getChildCount() >= 1) {
                    stylePreviewCard(container.getChildAt(0), ctx, dark);
                }
                if (container.getChildCount() >= 2) {
                    styleActionMenu(container.getChildAt(1), ctx, dark);
                }

                // Messenger may build and add the action menu asynchronously in A0H after onCreateView.
                container.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                    @Override
                    public void onChildViewAdded(View parent, View child) {
                        if (child != null && parent instanceof ViewGroup
                            && ((ViewGroup) parent).indexOfChild(child) >= 1) {
                            styleActionMenu(child, ctx, dark);
                        }
                    }

                    @Override
                    public void onChildViewRemoved(View parent, View child) { }
                });
            }
        } catch (Throwable failure) {
            Log.w(TAG, "Unable to style iPhone preview views", failure);
        }
    }

    /**
     * Called when InboxThreadPreviewDialogFragment reveals the preview (A0J).
     * Applies iOS-style live backdrop blur, tactile haptic feedback, and spring Peek & Pop motion.
     */
    public static void onPreviewReveal(Object fragment) {
        if (fragment == null) return;
        try {
            WeakReference<View> ref = ROOT_VIEWS.get(fragment);
            View rootView = ref != null ? ref.get() : null;
            if (!(rootView instanceof ViewGroup)) return;
            ViewGroup root = (ViewGroup) rootView;
            Context ctx = root.getContext();
            boolean dark = MessengerEnv.isDarkMode(ctx);

            // 1. Live backdrop blur on host Activity window (API 31+ RenderEffect, API 28-30 snapshot blur).
            applyBackdropBlur(fragment, root, ctx, dark);

            // 2. Tactile iOS peek haptic feedback.
            try {
                root.performHapticFeedback(
                    HapticFeedbackConstants.LONG_PRESS,
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                );
            } catch (Throwable ignored) { }

            // 3. Spring Peek & Pop animation on the preview card and staggered action menu.
            ViewGroup container = findPreviewContainer(root);
            if (container == null) return;

            View previewCard = container.getChildCount() >= 1 ? container.getChildAt(0) : null;
            View actionMenu = container.getChildCount() >= 2 ? container.getChildAt(1) : null;

            if (previewCard != null) {
                stylePreviewCard(previewCard, ctx, dark);
                float liftPx = MessengerUi.dp(ctx, 18);
                previewCard.setScaleX(0.86f);
                previewCard.setScaleY(0.86f);
                previewCard.setTranslationY(liftPx);
                previewCard.setAlpha(0.01f);
                previewCard.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(290L)
                    .setInterpolator(new OvershootInterpolator(1.08f))
                    .start();
            }

            if (actionMenu != null) {
                styleActionMenu(actionMenu, ctx, dark);
                float dropPx = -MessengerUi.dp(ctx, 14);
                actionMenu.setScaleX(0.90f);
                actionMenu.setScaleY(0.90f);
                actionMenu.setTranslationY(dropPx);
                actionMenu.setAlpha(0f);
                actionMenu.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .alpha(1f)
                    .setStartDelay(55L)
                    .setDuration(240L)
                    .setInterpolator(new OvershootInterpolator(0.92f))
                    .start();
            }

            if (root.getChildCount() >= 1) {
                View scrim = root.getChildAt(0);
                if (scrim != null && scrim.getTag(BLUR_OVERLAY_TAG) == null) {
                    scrim.animate()
                        .alpha(1f)
                        .setDuration(220L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
                }
            }
        } catch (Throwable failure) {
            Log.w(TAG, "Unable to run iPhone Peek & Pop reveal", failure);
        }
    }

    /**
     * Called from InboxThreadPreviewDialogFragment.onDismiss and onDestroyView.
     * Always clears any backdrop RenderEffect blur so the underlying Inbox is never left blurred.
     */
    public static void onPreviewDismissed(Object fragment) {
        if (fragment == null) return;
        try {
            WeakReference<View> targetRef = BLURRED_TARGETS.remove(fragment);
            if (targetRef != null) {
                View target = targetRef.get();
                if (target != null && Build.VERSION.SDK_INT >= 31) {
                    target.setRenderEffect(null);
                }
            }
            ROOT_VIEWS.remove(fragment);
        } catch (Throwable ignored) { }
    }

    private static ViewGroup findPreviewContainer(ViewGroup root) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child instanceof LinearLayout) {
                return (ViewGroup) child;
            }
        }
        return null;
    }

    private static void stylePreviewCard(View card, Context ctx, boolean dark) {
        if (card == null) return;
        final float radius = MessengerUi.dp(ctx, 24);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        card.setClipToOutline(true);
        card.setElevation(MessengerUi.dp(ctx, 22));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            card.setOutlineAmbientShadowColor(dark ? 0xB3000000 : 0x33001A40);
            card.setOutlineSpotShadowColor(dark ? 0xD9000000 : 0x52001A40);
        }
        card.invalidateOutline();
    }

    private static void styleActionMenu(View menu, Context ctx, boolean dark) {
        if (menu == null) return;
        final float radius = MessengerUi.dp(ctx, 20);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(radius);
        bg.setColor(dark ? 0xEB1E222B : 0xF2FFFFFF);
        bg.setStroke(
            Math.max(1, MessengerUi.dp(ctx, 1)),
            dark ? 0x26FFFFFF : 0x1A000000
        );
        menu.setBackground(bg);
        menu.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        menu.setClipToOutline(true);
        menu.setElevation(MessengerUi.dp(ctx, 18));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            menu.setOutlineAmbientShadowColor(dark ? 0xA6000000 : 0x26001A40);
            menu.setOutlineSpotShadowColor(dark ? 0xCC000000 : 0x40001A40);
        }

        ViewGroup.LayoutParams rawLp = menu.getLayoutParams();
        if (rawLp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) rawLp;
            int targetTop = MessengerUi.dp(ctx, 12);
            if (lp.topMargin != targetTop) {
                lp.topMargin = targetTop;
                menu.setLayoutParams(lp);
            }
        }
        menu.setTag(STYLED_MENU_TAG, Boolean.TRUE);
        menu.invalidateOutline();
    }

    private static void applyBackdropBlur(Object fragment, ViewGroup root, Context ctx, boolean dark) {
        Activity host = findActivity(ctx);
        if (host == null || host.getWindow() == null) return;

        View hostContent = host.getWindow().getDecorView().findViewById(android.R.id.content);
        if (hostContent == null) hostContent = host.getWindow().getDecorView();

        if (Build.VERSION.SDK_INT >= 31) {
            try {
                float blurRadius = Math.max(18f, 22f * ctx.getResources().getDisplayMetrics().density * 0.5f);
                hostContent.setRenderEffect(
                    RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP)
                );
                BLURRED_TARGETS.put(fragment, new WeakReference<>(hostContent));
            } catch (Throwable ignored) { }
            return;
        }

        // API 28-30 fallback: fast downsampled software blur snapshot behind the dim scrim.
        try {
            if (root.findViewWithTag(BLUR_OVERLAY_TAG) != null) return;
            int w = hostContent.getWidth();
            int h = hostContent.getHeight();
            if (w <= 0 || h <= 0) return;

            int bw = Math.max(24, w / 10);
            int bh = Math.max(24, h / 10);
            Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            c.scale((float) bw / w, (float) bh / h);
            hostContent.draw(c);
            fastBoxBlur(bmp, bw, bh, 4);

            ImageView blurBg = new ImageView(ctx);
            blurBg.setTag(BLUR_OVERLAY_TAG);
            blurBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            blurBg.setImageBitmap(bmp);
            blurBg.setAlpha(0f);
            root.addView(blurBg, 0, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ));
            blurBg.animate()
                .alpha(1f)
                .setDuration(200L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        } catch (Throwable ignored) { }
    }

    private static Activity findActivity(Context context) {
        Context cur = context;
        int depth = 0;
        while (cur instanceof ContextWrapper && depth++ < 10) {
            if (cur instanceof Activity) return (Activity) cur;
            cur = ((ContextWrapper) cur).getBaseContext();
        }
        return null;
    }

    private static void fastBoxBlur(Bitmap bmp, int w, int h, int radius) {
        int[] px = new int[w * h];
        int[] tmp = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int div = radius * 2 + 1;
        for (int pass = 0; pass < 2; pass++) {
            for (int y = 0; y < h; y++) {
                int row = y * w;
                int r = 0, g = 0, b = 0;
                for (int i = -radius; i <= radius; i++) {
                    int c = px[row + clamp(i, 0, w - 1)];
                    r += (c >> 16) & 0xFF;
                    g += (c >> 8) & 0xFF;
                    b += c & 0xFF;
                }
                for (int x = 0; x < w; x++) {
                    tmp[row + x] = 0xFF000000 | ((r / div) << 16) | ((g / div) << 8) | (b / div);
                    int outC = px[row + clamp(x - radius, 0, w - 1)];
                    int inC = px[row + clamp(x + radius + 1, 0, w - 1)];
                    r += ((inC >> 16) & 0xFF) - ((outC >> 16) & 0xFF);
                    g += ((inC >> 8) & 0xFF) - ((outC >> 8) & 0xFF);
                    b += (inC & 0xFF) - (outC & 0xFF);
                }
            }
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0;
                for (int i = -radius; i <= radius; i++) {
                    int c = tmp[clamp(i, 0, h - 1) * w + x];
                    r += (c >> 16) & 0xFF;
                    g += (c >> 8) & 0xFF;
                    b += c & 0xFF;
                }
                for (int y = 0; y < h; y++) {
                    px[y * w + x] = 0xFF000000 | ((r / div) << 16) | ((g / div) << 8) | (b / div);
                    int outC = tmp[clamp(y - radius, 0, h - 1) * w + x];
                    int inC = tmp[clamp(y + radius + 1, 0, h - 1) * w + x];
                    r += ((inC >> 16) & 0xFF) - ((outC >> 16) & 0xFF);
                    g += ((inC >> 8) & 0xFF) - ((outC >> 8) & 0xFF);
                    b += (inC & 0xFF) - (outC & 0xFF);
                }
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : Math.min(v, max);
    }
}
