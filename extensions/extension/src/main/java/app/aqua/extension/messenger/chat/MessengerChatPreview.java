package app.aqua.extension.messenger.chat;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;

import app.aqua.extension.messenger.settings.MessengerPrefs;
import app.aqua.extension.messenger.shared.MessengerEnv;
import app.aqua.extension.messenger.shared.MessengerUi;

/**
 * Controls Messenger long-press chat preview unlocking (including E2EE and Message Requests),
 * bigger preview dimensions, and authentic iPhone-style Peek & Pop UX:
 * - Live blurred backdrop with tactile haptic feedback
 * - Pronounced spring zoom-in on Peek and smooth zoom-out shrink on dismiss
 * - Read-only vertical scrolling inside the preview card (while quick tap still Pops into chat)
 * - Compact 4-item native Messenger action menu (preserves Messenger's native styling untouched)
 */
@SuppressWarnings("unused")
public final class MessengerChatPreview {
    private static final String TAG = "AquaMsgPreview";
    private static final int BLUR_OVERLAY_TAG = 0x7E5A7301;
    private static final int SCROLL_HOOK_TAG = 0x7E5A7303;
    private static final int DISMISS_HOOK_TAG = 0x7E5A7304;
    private static final int MAX_IOS_MENU_ITEMS = 4;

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

    /**
     * Trims Messenger's long-press action list down to a compact iPhone-style set of up to 4
     * essential actions (Unread/Read, Mute, Accept/Restrict/Archive, Delete) while letting
     * Messenger render the menu 100% natively.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static List trimActionMenuItems(List original) {
        if (original == null || original.size() <= MAX_IOS_MENU_ITEMS || !previewOnLongPressEnabled()) {
            return original;
        }
        try {
            Object markUnreadItem = null;
            Object muteItem = null;
            Object acceptItem = null;
            Object archiveOrRestrictItem = null;
            Object deleteItem = null;
            List<Object> others = new ArrayList<>();

            for (Object item : original) {
                if (item == null) continue;
                String label = extractItemLabel(item).toLowerCase(Locale.ROOT);
                if (deleteItem == null && matchesAny(label, "delete", "xóa", "xoá", "remove")) {
                    deleteItem = item;
                } else if (markUnreadItem == null && matchesAny(label, "unread", "mark as read", "chưa đọc", "đã đọc")) {
                    markUnreadItem = item;
                } else if (muteItem == null && matchesAny(label, "mute", "unmute", "tắt thông báo", "bật thông báo", "tắt tiếng")) {
                    muteItem = item;
                } else if (acceptItem == null && matchesAny(label, "accept", "chấp nhận")) {
                    acceptItem = item;
                } else if (archiveOrRestrictItem == null && matchesAny(label, "restrict", "archive", "ignore", "hạn chế", "lưu trữ", "bỏ qua")) {
                    archiveOrRestrictItem = item;
                } else {
                    others.add(item);
                }
            }

            List<Object> compact = new ArrayList<>(MAX_IOS_MENU_ITEMS);
            if (acceptItem != null) compact.add(acceptItem);
            if (markUnreadItem != null && compact.size() < MAX_IOS_MENU_ITEMS) compact.add(markUnreadItem);
            if (muteItem != null && compact.size() < MAX_IOS_MENU_ITEMS) compact.add(muteItem);
            if (archiveOrRestrictItem != null && compact.size() < MAX_IOS_MENU_ITEMS - (deleteItem != null ? 1 : 0)) {
                compact.add(archiveOrRestrictItem);
            }
            for (Object extra : others) {
                if (compact.size() >= MAX_IOS_MENU_ITEMS - (deleteItem != null ? 1 : 0)) break;
                compact.add(extra);
            }
            if (deleteItem != null && compact.size() < MAX_IOS_MENU_ITEMS) {
                compact.add(deleteItem);
            }
            return compact.isEmpty() ? original : compact;
        } catch (Throwable ignored) {
            return original;
        }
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
     * Prepares iPhone Peek card geometry, enables read-only inner chat scrolling, attaches smooth
     * zoom-out dismiss on scrim tap, and keeps Messenger's native action menu look intact.
     */
    public static void onPreviewViewCreated(Object fragment, View rootView) {
        if (fragment == null || !(rootView instanceof ViewGroup)) return;
        try {
            ROOT_VIEWS.put(fragment, new WeakReference<>(rootView));
            ViewGroup root = (ViewGroup) rootView;
            Context ctx = root.getContext();
            boolean dark = MessengerEnv.isDarkMode(ctx);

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
                    View previewCard = container.getChildAt(0);
                    stylePreviewCard(previewCard, ctx, dark);
                    enablePreviewScrolling(previewCard);
                    // Start shrunk & hidden so there is zero full-size flash before spring zoom-in.
                    previewCard.setScaleX(0.68f);
                    previewCard.setScaleY(0.68f);
                    previewCard.setAlpha(0f);
                }
                if (container.getChildCount() >= 2) {
                    adjustActionMenuSpacing(container.getChildAt(1), ctx);
                }

                // Messenger builds and attaches the native action menu lazily in A0H.
                container.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                    @Override
                    public void onChildViewAdded(View parent, View child) {
                        if (child != null && parent instanceof ViewGroup
                            && ((ViewGroup) parent).indexOfChild(child) >= 1) {
                            adjustActionMenuSpacing(child, ctx);
                        }
                    }

                    @Override
                    public void onChildViewRemoved(View parent, View child) { }
                });
            }

            attachSmoothZoomOutOnScrimTap(fragment, root, container, ctx);
        } catch (Throwable failure) {
            Log.w(TAG, "Unable to prepare iPhone preview views", failure);
        }
    }

    /**
     * Called when InboxThreadPreviewDialogFragment reveals the preview (A0J).
     * Runs authentic iPhone Peek & Pop spring zoom-in, live backdrop blur, and haptic feedback.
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

            // 1. Live backdrop blur on host Activity window.
            applyBackdropBlur(fragment, root, ctx, dark);

            // 2. Tactile iOS peek haptic feedback.
            try {
                root.performHapticFeedback(
                    HapticFeedbackConstants.LONG_PRESS,
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                );
            } catch (Throwable ignored) { }

            ViewGroup container = findPreviewContainer(root);
            if (container == null) return;

            View previewCard = container.getChildCount() >= 1 ? container.getChildAt(0) : null;
            View actionMenu = container.getChildCount() >= 2 ? container.getChildAt(1) : null;

            // 3. Pronounced iPhone spring zoom-in on the preview card (0.68x -> 1.0x with gentle overshoot).
            if (previewCard != null) {
                stylePreviewCard(previewCard, ctx, dark);
                enablePreviewScrolling(previewCard);
                previewCard.post(() -> {
                    int w = previewCard.getWidth();
                    int h = previewCard.getHeight();
                    if (w > 0 && h > 0) {
                        previewCard.setPivotX(w * 0.5f);
                        previewCard.setPivotY(h * 0.5f);
                    }
                    previewCard.animate().cancel();
                    previewCard.setScaleX(0.68f);
                    previewCard.setScaleY(0.68f);
                    previewCard.setTranslationY(MessengerUi.dp(ctx, 28));
                    previewCard.setAlpha(0.01f);
                    previewCard.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationY(0f)
                        .alpha(1f)
                        .setDuration(330L)
                        .setInterpolator(new OvershootInterpolator(1.15f))
                        .start();
                });
            }

            // 4. Staggered spring zoom-in on Messenger's native action menu (0.78x -> 1.0x).
            if (actionMenu != null) {
                adjustActionMenuSpacing(actionMenu, ctx);
                actionMenu.post(() -> {
                    int mw = actionMenu.getWidth();
                    if (mw > 0) {
                        actionMenu.setPivotX(mw * 0.5f);
                        actionMenu.setPivotY(0f);
                    }
                    actionMenu.animate().cancel();
                    actionMenu.setScaleX(0.78f);
                    actionMenu.setScaleY(0.78f);
                    actionMenu.setTranslationY(-MessengerUi.dp(ctx, 14));
                    actionMenu.setAlpha(0f);
                    actionMenu.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationY(0f)
                        .alpha(1f)
                        .setStartDelay(65L)
                        .setDuration(260L)
                        .setInterpolator(new OvershootInterpolator(0.95f))
                        .start();
                });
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
            clearBlur(fragment);
            ROOT_VIEWS.remove(fragment);
        } catch (Throwable ignored) { }
    }

    private static void clearBlur(Object fragment) {
        WeakReference<View> targetRef = BLURRED_TARGETS.remove(fragment);
        if (targetRef != null) {
            View target = targetRef.get();
            if (target != null && Build.VERSION.SDK_INT >= 31) {
                target.setRenderEffect(null);
            }
        }
    }

    /**
     * Enables smooth vertical scrolling of the real chat message list inside the preview card
     * while preserving quick tap-to-open ("Pop") and preventing accidental taps on message items.
     */
    private static void enablePreviewScrolling(View previewCard) {
        if (!(previewCard instanceof ViewGroup)) return;
        ViewGroup cardGroup = (ViewGroup) previewCard;
        if (cardGroup.getChildCount() < 2) return;

        final View contentHost = cardGroup.getChildAt(0);
        View overlayCandidate = null;
        for (int i = cardGroup.getChildCount() - 1; i >= 1; i--) {
            View child = cardGroup.getChildAt(i);
            if (child != null && !(child instanceof ViewGroup)) {
                overlayCandidate = child;
                break;
            }
        }
        if (overlayCandidate == null || Boolean.TRUE.equals(overlayCandidate.getTag(SCROLL_HOOK_TAG))) {
            return;
        }

        final View overlay = overlayCandidate;
        overlay.setTag(SCROLL_HOOK_TAG, Boolean.TRUE);
        final int touchSlop = ViewConfiguration.get(overlay.getContext()).getScaledTouchSlop();

        overlay.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private boolean dragging;
            private View scrollTarget;
            private final int[] overlayLoc = new int[2];
            private final int[] targetLoc = new int[2];

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = event.getX();
                    downY = event.getY();
                    dragging = false;
                    scrollTarget = findScrollableChild(contentHost);
                    if (scrollTarget != null) {
                        forwardToTarget(overlay, scrollTarget, event, overlayLoc, targetLoc);
                    }
                    return true;
                }

                if (action == MotionEvent.ACTION_MOVE) {
                    float dx = Math.abs(event.getX() - downX);
                    float dy = Math.abs(event.getY() - downY);
                    if (!dragging && dy > touchSlop && dy >= dx * 0.7f) {
                        dragging = true;
                        if (scrollTarget == null) {
                            scrollTarget = findScrollableChild(contentHost);
                        }
                    }
                    if (scrollTarget != null) {
                        forwardToTarget(overlay, scrollTarget, event, overlayLoc, targetLoc);
                    }
                    return true;
                }

                if (action == MotionEvent.ACTION_UP) {
                    if (dragging) {
                        if (scrollTarget != null) {
                            forwardToTarget(overlay, scrollTarget, event, overlayLoc, targetLoc);
                        }
                        dragging = false;
                        scrollTarget = null;
                        return true;
                    }
                    // Quick tap without scrolling -> cancel scroll target and Pop into full chat.
                    if (scrollTarget != null) {
                        MotionEvent cancel = MotionEvent.obtain(event);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        forwardToTarget(overlay, scrollTarget, cancel, overlayLoc, targetLoc);
                        cancel.recycle();
                        scrollTarget = null;
                    }
                    overlay.performClick();
                    return true;
                }

                if (action == MotionEvent.ACTION_CANCEL) {
                    if (scrollTarget != null) {
                        forwardToTarget(overlay, scrollTarget, event, overlayLoc, targetLoc);
                    }
                    dragging = false;
                    scrollTarget = null;
                    return true;
                }
                return false;
            }
        });
    }

    private static void forwardToTarget(
        View source,
        View target,
        MotionEvent event,
        int[] srcLoc,
        int[] dstLoc
    ) {
        try {
            source.getLocationOnScreen(srcLoc);
            target.getLocationOnScreen(dstLoc);
            MotionEvent copy = MotionEvent.obtain(event);
            copy.offsetLocation(srcLoc[0] - dstLoc[0], srcLoc[1] - dstLoc[1]);
            target.dispatchTouchEvent(copy);
            copy.recycle();
        } catch (Throwable ignored) { }
    }

    private static View findScrollableChild(View view) {
        if (view == null || view.getVisibility() != View.VISIBLE) return null;
        if (view.canScrollVertically(-1) || view.canScrollVertically(1)) {
            return view;
        }
        String cls = view.getClass().getName();
        if (cls.contains("RecyclerView") || cls.contains("ListView") || cls.contains("ScrollView")) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                View found = findScrollableChild(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    /**
     * Plays a crisp iPhone-style zoom-out shrink animation when the user taps outside the preview
     * card / menu to dismiss, then invokes Messenger's native root click dismiss handler.
     */
    private static void attachSmoothZoomOutOnScrimTap(
        Object fragment,
        ViewGroup root,
        ViewGroup container,
        Context ctx
    ) {
        if (root == null || container == null || Boolean.TRUE.equals(root.getTag(DISMISS_HOOK_TAG))) {
            return;
        }
        root.setTag(DISMISS_HOOK_TAG, Boolean.TRUE);
        final int touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();

        root.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private boolean dismissing;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (dismissing) return true;
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = event.getX();
                    downY = event.getY();
                    return true;
                }
                if (action == MotionEvent.ACTION_UP) {
                    float dx = Math.abs(event.getX() - downX);
                    float dy = Math.abs(event.getY() - downY);
                    if (dx <= touchSlop && dy <= touchSlop) {
                        dismissing = true;
                        runZoomOutAndDismiss(fragment, root, container, ctx);
                        return true;
                    }
                }
                return false;
            }
        });
    }

    private static void runZoomOutAndDismiss(
        Object fragment,
        ViewGroup root,
        ViewGroup container,
        Context ctx
    ) {
        clearBlur(fragment);
        View previewCard = container.getChildCount() >= 1 ? container.getChildAt(0) : null;
        View actionMenu = container.getChildCount() >= 2 ? container.getChildAt(1) : null;

        if (actionMenu != null) {
            actionMenu.animate().cancel();
            actionMenu.animate()
                .scaleX(0.80f)
                .scaleY(0.80f)
                .translationY(-MessengerUi.dp(ctx, 10))
                .alpha(0f)
                .setDuration(140L)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
        }
        if (root.getChildCount() >= 1) {
            View scrim = root.getChildAt(0);
            if (scrim != null) {
                scrim.animate().cancel();
                scrim.animate().alpha(0f).setDuration(155L).start();
            }
        }
        if (previewCard != null) {
            previewCard.animate().cancel();
            previewCard.animate()
                .scaleX(0.70f)
                .scaleY(0.70f)
                .translationY(MessengerUi.dp(ctx, 20))
                .alpha(0f)
                .setDuration(165L)
                .setInterpolator(new DecelerateInterpolator(1.8f))
                .withEndAction(() -> {
                    try {
                        root.performClick();
                    } catch (Throwable ignored) { }
                })
                .start();
        } else {
            root.performClick();
        }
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

    /**
     * Preserves Messenger's native action menu background, typography, icons, and theme completely,
     * adjusting only top spacing between the preview card and the native menu.
     */
    private static void adjustActionMenuSpacing(View menu, Context ctx) {
        if (menu == null) return;
        ViewGroup.LayoutParams rawLp = menu.getLayoutParams();
        if (rawLp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) rawLp;
            int targetTop = MessengerUi.dp(ctx, 10);
            if (lp.topMargin != targetTop) {
                lp.topMargin = targetTop;
                menu.setLayoutParams(lp);
            }
        }
    }

    private static String extractItemLabel(Object item) {
        StringBuilder sb = new StringBuilder();
        Class<?> cls = item.getClass();
        while (cls != null && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                if (f.getType() == String.class) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(item);
                        if (v instanceof String && !((String) v).isEmpty()) {
                            if (sb.length() > 0) sb.append(' ');
                            sb.append((String) v);
                        }
                    } catch (Throwable ignored) { }
                }
            }
            cls = cls.getSuperclass();
        }
        return sb.toString();
    }

    private static boolean matchesAny(String text, String... keywords) {
        if (text == null || text.isEmpty()) return false;
        for (String kw : keywords) {
            if (text.contains(kw)) return true;
        }
        return false;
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
