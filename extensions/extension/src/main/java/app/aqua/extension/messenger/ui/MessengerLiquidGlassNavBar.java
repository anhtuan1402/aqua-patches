package app.aqua.extension.messenger.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import app.aqua.extension.messenger.settings.MessengerPrefs;
import app.aqua.extension.messenger.shared.MessengerEnv;
import app.aqua.extension.messenger.shared.MessengerUi;

/**
 * Applies an iOS-inspired Liquid Glass floating capsule to Messenger's bottom navigation bar
 * (supporting both the floating tab-bar ViewGroup and Litho bottom bar without mutating Litho
 * child trees) and adds a matching specular Liquid Glass frame to the long-press chat preview card.
 * Supports live toggling in Aqua Settings.
 */
@SuppressWarnings("unused")
public final class MessengerLiquidGlassNavBar {
    private static final String TAG = "AquaMsgGlass";
    private static final int HOLDER_TAG = 0x7E5A7201;
    private static final int PREVIEW_TAG = 0x7E5A7202;
    private static final float BACKDROP_SCALE = 0.25f;
    private static final long MIN_CAPTURE_INTERVAL_MS = 28L;

    private static final Set<View> ACTIVE_BARS = Collections.synchronizedSet(
        Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<View> ACTIVE_ROOTS = Collections.synchronizedSet(
        Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<View> ACTIVE_PREVIEWS = Collections.synchronizedSet(
        Collections.newSetFromMap(new WeakHashMap<>()));

    private MessengerLiquidGlassNavBar() { }

    public static boolean isEnabled(Context context) {
        return MessengerPrefs.bool(
            context,
            MessengerPrefs.LIQUID_GLASS_NAV_BAR,
            MessengerPrefs.DEFAULT_LIQUID_GLASS_NAV_BAR
        );
    }

    /** Called when Messenger's floating tab-bar ViewGroup attaches to window. */
    public static void attachTabBar(View tabBar) {
        if (tabBar == null) return;
        try {
            ACTIVE_BARS.add(tabBar);
            Holder holder = getOrCreateHolder(tabBar);
            apply(holder);
        } catch (Throwable failure) {
            Log.w(TAG, "Unable to attach Liquid Glass to tab bar", failure);
        }
    }

    /** Called from M4TabNavigationFragment.onViewCreated(View, Bundle). */
    public static void attachToNavRoot(View rootView) {
        if (!(rootView instanceof ViewGroup)) return;
        try {
            ACTIVE_ROOTS.add(rootView);
            Runnable scan = () -> scanAndAttachBottomBar((ViewGroup) rootView);
            rootView.post(scan);
            rootView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (r - l != or - ol || b - t != ob - ot) {
                    v.post(scan);
                }
            });
        } catch (Throwable failure) {
            Log.w(TAG, "Unable to watch Messenger navigation root", failure);
        }
    }

    /** Called on InboxThreadPreviewDialogFragment's preview container FrameLayout. */
    public static void stylePreviewCard(View previewContainer) {
        if (previewContainer == null) return;
        try {
            ACTIVE_PREVIEWS.add(previewContainer);
            applyPreviewGlass(previewContainer);
        } catch (Throwable failure) {
            Log.w(TAG, "Unable to apply Liquid Glass preview rim", failure);
        }
    }

    /** Called live when the user flips the Liquid Glass switch in Aqua Settings. */
    public static void refreshAll() {
        synchronized (ACTIVE_BARS) {
            for (View bar : ACTIVE_BARS) {
                if (bar == null) continue;
                bar.post(() -> {
                    Object tag = bar.getTag(HOLDER_TAG);
                    if (tag instanceof Holder) {
                        apply((Holder) tag);
                    }
                });
            }
        }
        synchronized (ACTIVE_ROOTS) {
            for (View root : ACTIVE_ROOTS) {
                if (root instanceof ViewGroup) {
                    root.post(() -> scanAndAttachBottomBar((ViewGroup) root));
                }
            }
        }
        synchronized (ACTIVE_PREVIEWS) {
            for (View preview : ACTIVE_PREVIEWS) {
                if (preview != null) {
                    preview.post(() -> applyPreviewGlass(preview));
                }
            }
        }
    }

    private static void scanAndAttachBottomBar(ViewGroup root) {
        if (root == null || root.getWidth() <= 0 || root.getHeight() <= 0) return;
        // Skip if we already attached a direct floating tab bar inside this root.
        View candidate = findBottomNavBar(root, root.getWidth(), root.getHeight(), 0);
        if (candidate != null) {
            attachTabBar(candidate);
        }
    }

    private static View findBottomNavBar(ViewGroup parent, int rootW, int rootH, int depth) {
        if (depth > 4) return null;
        Context ctx = parent.getContext();
        int minH = MessengerUi.dp(ctx, 42);
        int maxH = MessengerUi.dp(ctx, 118);
        int bottomTolerance = MessengerUi.dp(ctx, 128);

        View best = null;
        int bestBottom = -1;

        int[] rootLoc = new int[2];
        int[] childLoc = new int[2];
        parent.getLocationInWindow(rootLoc);
        int rootBottomY = rootLoc[1] + parent.getHeight();

        for (int i = parent.getChildCount() - 1; i >= 0; i--) {
            View child = parent.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;

            // If this child is already our tracked floating tab bar, return it immediately.
            if (child.getTag(HOLDER_TAG) instanceof Holder) {
                return child;
            }

            int w = child.getWidth();
            int h = child.getHeight();
            if (w >= rootW * 0.68f && h >= minH && h <= maxH) {
                child.getLocationInWindow(childLoc);
                int childBottom = childLoc[1] + h;
                if (childBottom >= rootBottomY - bottomTolerance && childBottom >= bestBottom) {
                    String cls = child.getClass().getName();
                    if (!cls.contains("RecyclerView") && !cls.contains("ViewPager") && !cls.contains("ScrollView")) {
                        best = child;
                        bestBottom = childBottom;
                    }
                }
            }
            if (best == null && child instanceof ViewGroup && h > maxH) {
                View nested = findBottomNavBar((ViewGroup) child, rootW, rootH, depth + 1);
                if (nested != null) return nested;
            }
        }
        return best;
    }

    private static Holder getOrCreateHolder(View tabBar) {
        Object existing = tabBar.getTag(HOLDER_TAG);
        if (existing instanceof Holder) return (Holder) existing;

        Holder holder = new Holder(tabBar);
        tabBar.setTag(HOLDER_TAG, holder);

        tabBar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (!holder.applied) return;
            if (r - l != or - ol || b - t != ob - ot) {
                v.invalidateOutline();
                updateFloatingOverlap(holder);
                if (holder.glassDrawable != null) {
                    holder.glassDrawable.markDirty();
                }
                if (holder.rimOverlay != null) {
                    holder.rimOverlay.setBounds(0, 0, r - l, b - t);
                }
            }
        });

        tabBar.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                apply(holder);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                detachPreDraw(holder);
            }
        });
        return holder;
    }

    private static void apply(Holder holder) {
        View tabBar = holder.tabBar;
        Context ctx = tabBar.getContext();
        if (!isEnabled(ctx)) {
            restoreStock(holder);
            return;
        }

        boolean dark = MessengerEnv.isDarkMode(ctx);
        holder.applied = true;

        // Find the sibling content view behind the tab bar and detach the capsule into a true
        // floating overlay so scrolling chats pass directly underneath the Liquid Glass bar.
        if (tabBar.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) tabBar.getParent();
            parent.setClipChildren(false);
            parent.setClipToPadding(false);
            if (parent.getParent() instanceof ViewGroup) {
                ViewGroup grandParent = (ViewGroup) parent.getParent();
                grandParent.setClipChildren(false);
                grandParent.setClipToPadding(false);
            }
            if (!holder.savedParentBg) {
                holder.origParentBackground = parent.getBackground();
                holder.savedParentBg = true;
            }
            // Clear opaque parent dock background so content shows cleanly around the floating pill.
            if (parent.getBackground() != null) {
                parent.setBackground(null);
            }
            View content = findBackdropContent(parent, tabBar);
            if (content == null && parent.getParent() instanceof ViewGroup) {
                content = findBackdropContent((ViewGroup) parent.getParent(), parent);
            }
            if (content != null) {
                holder.contentView = new WeakReference<>(content);
            }
        }

        if (holder.glassDrawable == null) {
            holder.glassDrawable = new LiquidGlassDrawable(ctx, holder);
        }
        holder.glassDrawable.setDarkMode(dark);
        tabBar.setBackground(holder.glassDrawable);

        // Add subtle top specular rim overlay so glass reflections sit cleanly above content edges.
        if (holder.rimOverlay == null) {
            holder.rimOverlay = new GlassRimDrawable(ctx, true);
        }
        holder.rimOverlay.setDarkMode(dark);
        holder.rimOverlay.setBounds(0, 0, tabBar.getWidth(), tabBar.getHeight());
        tabBar.getOverlay().remove(holder.rimOverlay);
        tabBar.getOverlay().add(holder.rimOverlay);

        // Floating pill geometry + elevation + ambient/spot shadows.
        tabBar.setOutlineProvider(PILL_OUTLINE);
        tabBar.setClipToOutline(true);
        tabBar.setElevation(MessengerUi.dp(ctx, 18));
        tabBar.setTranslationZ(MessengerUi.dp(ctx, 6));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            tabBar.setOutlineAmbientShadowColor(dark ? 0xB3000000 : 0x2E002855);
            tabBar.setOutlineSpotShadowColor(dark ? 0xD9000000 : 0x48002855);
        }

        updateFloatingOverlap(holder);

        // Remove opaque solid backgrounds on immediate inner wrappers if any so glass shows through.
        clearInnerOpaqueFill(tabBar);

        attachPreDraw(holder);
        holder.glassDrawable.markDirty();
        tabBar.invalidateOutline();
        tabBar.invalidate();
    }

    private static void updateFloatingOverlap(Holder holder) {
        View tabBar = holder.tabBar;
        Context ctx = tabBar.getContext();
        int hMargin = MessengerUi.dp(ctx, 18);
        int extraLift = MessengerUi.dp(ctx, 12);
        int barH = tabBar.getHeight() > 0 ? tabBar.getHeight() : MessengerUi.dp(ctx, 60);

        ViewGroup.LayoutParams rawLp = tabBar.getLayoutParams();
        if (rawLp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) rawLp;
            int targetLeft = Math.max(holder.origMarginLeft, hMargin);
            int targetRight = Math.max(holder.origMarginRight, hMargin);
            int targetBottom = holder.origMarginBottom + extraLift;
            int targetTop = holder.origMarginTop;

            ViewParent parent = tabBar.getParent();
            boolean parentIsVerticalLl = parent instanceof android.widget.LinearLayout
                && ((android.widget.LinearLayout) parent).getOrientation()
                    == android.widget.LinearLayout.VERTICAL;
            if (parentIsVerticalLl) {
                targetTop = -(barH + extraLift);
                tabBar.bringToFront();
            } else if (parent instanceof ViewGroup) {
                ViewGroup pGroup = (ViewGroup) parent;
                // Handle thin bottom-bar wrapper nested inside a vertical LinearLayout.
                if (pGroup.getHeight() > 0
                    && pGroup.getHeight() <= MessengerUi.dp(ctx, 128)
                    && pGroup.getParent() instanceof android.widget.LinearLayout
                    && ((android.widget.LinearLayout) pGroup.getParent()).getOrientation()
                        == android.widget.LinearLayout.VERTICAL
                    && pGroup.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams plp = (ViewGroup.MarginLayoutParams) pGroup.getLayoutParams();
                    if (!holder.savedWrapperTopMargin) {
                        holder.origWrapperTopMargin = plp.topMargin;
                        holder.savedWrapperTopMargin = true;
                    }
                    int desiredWrapperTop = -(barH + extraLift);
                    if (plp.topMargin != desiredWrapperTop) {
                        plp.topMargin = desiredWrapperTop;
                        pGroup.setLayoutParams(plp);
                    }
                    pGroup.bringToFront();
                } else {
                    tabBar.bringToFront();
                }
            }

            if (lp.leftMargin != targetLeft
                || lp.rightMargin != targetRight
                || lp.bottomMargin != targetBottom
                || lp.topMargin != targetTop) {
                lp.leftMargin = targetLeft;
                lp.rightMargin = targetRight;
                lp.bottomMargin = targetBottom;
                lp.topMargin = targetTop;
                tabBar.setLayoutParams(lp);
            }
        }
    }

    private static void restoreStock(Holder holder) {
        View tabBar = holder.tabBar;
        holder.applied = false;
        detachPreDraw(holder);

        if (holder.rimOverlay != null) {
            tabBar.getOverlay().remove(holder.rimOverlay);
        }
        tabBar.setBackground(holder.origBackground);
        tabBar.setElevation(holder.origElevation);
        tabBar.setTranslationZ(0f);
        tabBar.setOutlineProvider(holder.origOutlineProvider);
        tabBar.setClipToOutline(holder.origClipToOutline);
        if (tabBar.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) tabBar.getParent();
            if (holder.savedParentBg) {
                parent.setBackground(holder.origParentBackground);
            }
            if (holder.savedWrapperTopMargin && parent.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams plp = (ViewGroup.MarginLayoutParams) parent.getLayoutParams();
                if (plp.topMargin != holder.origWrapperTopMargin) {
                    plp.topMargin = holder.origWrapperTopMargin;
                    parent.setLayoutParams(plp);
                }
            }
        }

        ViewGroup.LayoutParams rawLp = tabBar.getLayoutParams();
        if (rawLp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) rawLp;
            if (lp.leftMargin != holder.origMarginLeft
                || lp.rightMargin != holder.origMarginRight
                || lp.bottomMargin != holder.origMarginBottom
                || lp.topMargin != holder.origMarginTop) {
                lp.leftMargin = holder.origMarginLeft;
                lp.rightMargin = holder.origMarginRight;
                lp.bottomMargin = holder.origMarginBottom;
                lp.topMargin = holder.origMarginTop;
                tabBar.setLayoutParams(lp);
            }
        }
        tabBar.invalidate();
    }

    private static void applyPreviewGlass(View previewContainer) {
        Context ctx = previewContainer.getContext();
        boolean enabled = isEnabled(ctx);
        Object existing = previewContainer.getTag(PREVIEW_TAG);
        GlassRimDrawable rim = (existing instanceof GlassRimDrawable) ? (GlassRimDrawable) existing : null;

        if (!enabled) {
            if (rim != null) {
                previewContainer.getOverlay().remove(rim);
            }
            return;
        }

        boolean dark = MessengerEnv.isDarkMode(ctx);
        if (rim == null) {
            rim = new GlassRimDrawable(ctx, false);
            previewContainer.setTag(PREVIEW_TAG, rim);
            GlassRimDrawable finalRim = rim;
            previewContainer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                finalRim.setBounds(0, 0, r - l, b - t)
            );
        }
        rim.setDarkMode(dark);
        rim.setBounds(0, 0, previewContainer.getWidth(), previewContainer.getHeight());
        previewContainer.getOverlay().remove(rim);
        previewContainer.getOverlay().add(rim);
        previewContainer.setElevation(MessengerUi.dp(ctx, 18));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            previewContainer.setOutlineAmbientShadowColor(dark ? 0x99000000 : 0x26002855);
            previewContainer.setOutlineSpotShadowColor(dark ? 0xCC000000 : 0x42002855);
        }
        previewContainer.invalidate();
    }

    private static void clearInnerOpaqueFill(View tabBar) {
        if (!(tabBar instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) tabBar;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (child != null && child.getBackground() != null) {
                child.setBackground(null);
            }
        }
    }

    private static View findBackdropContent(ViewGroup parent, View tabBar) {
        View best = null;
        int bestArea = 0;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View sibling = parent.getChildAt(i);
            if (sibling == null || sibling == tabBar || sibling.getVisibility() != View.VISIBLE) continue;
            int area = sibling.getWidth() * sibling.getHeight();
            if (area > bestArea) {
                bestArea = area;
                best = sibling;
            }
        }
        return best;
    }

    private static void attachPreDraw(Holder holder) {
        if (holder.preDrawListener != null) return;
        View target = holder.contentView != null ? holder.contentView.get() : null;
        if (target == null) target = holder.tabBar;
        ViewTreeObserver vto = target.getViewTreeObserver();
        if (vto == null || !vto.isAlive()) return;
        holder.preDrawTarget = new WeakReference<>(target);
        holder.preDrawListener = () -> {
            if (holder.applied && holder.glassDrawable != null) {
                holder.glassDrawable.onContentPreDraw();
            }
            return true;
        };
        vto.addOnPreDrawListener(holder.preDrawListener);
    }

    private static void detachPreDraw(Holder holder) {
        if (holder.preDrawListener == null) return;
        View target = holder.preDrawTarget != null ? holder.preDrawTarget.get() : null;
        if (target != null) {
            ViewTreeObserver vto = target.getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                vto.removeOnPreDrawListener(holder.preDrawListener);
            }
        }
        holder.preDrawListener = null;
        holder.preDrawTarget = null;
    }

    private static final ViewOutlineProvider PILL_OUTLINE = new ViewOutlineProvider() {
        @Override
        public void getOutline(View view, Outline outline) {
            int w = view.getWidth();
            int h = view.getHeight();
            if (w <= 0 || h <= 0) return;
            outline.setRoundRect(0, 0, w, h, Math.min(h * 0.5f, MessengerUi.dp(view.getContext(), 28)));
        }
    };

    private static final class Holder {
        final View tabBar;
        final Drawable origBackground;
        final float origElevation;
        final boolean origClipToOutline;
        final ViewOutlineProvider origOutlineProvider;
        final int origMarginLeft;
        final int origMarginRight;
        final int origMarginBottom;
        final int origMarginTop;

        Drawable origParentBackground;
        boolean savedParentBg;
        int origWrapperTopMargin;
        boolean savedWrapperTopMargin;
        WeakReference<View> contentView;
        WeakReference<View> preDrawTarget;
        ViewTreeObserver.OnPreDrawListener preDrawListener;
        LiquidGlassDrawable glassDrawable;
        GlassRimDrawable rimOverlay;
        boolean applied;

        Holder(View tabBar) {
            this.tabBar = tabBar;
            this.origBackground = tabBar.getBackground();
            this.origElevation = tabBar.getElevation();
            this.origClipToOutline = tabBar.getClipToOutline();
            this.origOutlineProvider = tabBar.getOutlineProvider();
            ViewGroup.LayoutParams rawLp = tabBar.getLayoutParams();
            if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) rawLp;
                this.origMarginLeft = lp.leftMargin;
                this.origMarginRight = lp.rightMargin;
                this.origMarginBottom = lp.bottomMargin;
                this.origMarginTop = lp.topMargin;
            } else {
                this.origMarginLeft = 0;
                this.origMarginRight = 0;
                this.origMarginBottom = 0;
                this.origMarginTop = 0;
            }
        }
    }

    /**
     * Self-contained Liquid Glass capsule background drawable with live blurred backdrop sampling,
     * vibrancy saturation boost, translucent glass gradient, and subtle Messenger blue caustic glow.
     */
    private static final class LiquidGlassDrawable extends Drawable {
        private final Context context;
        private final Holder holder;
        private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path clipPath = new Path();
        private final int[] barLoc = new int[2];
        private final int[] contentLoc = new int[2];

        private Bitmap buffer;
        private Canvas bufferCanvas;
        private int[] blurPixels;
        private int[] blurTemp;
        private long lastCaptureMs;
        private boolean dirty = true;
        private boolean capturing;
        private boolean darkMode;

        LiquidGlassDrawable(Context context, Holder holder) {
            this.context = context;
            this.holder = holder;
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(1.36f);
            bitmapPaint.setColorFilter(new ColorMatrixColorFilter(cm));
        }

        void setDarkMode(boolean dark) {
            if (this.darkMode != dark) {
                this.darkMode = dark;
                dirty = true;
                invalidateSelf();
            }
        }

        void markDirty() {
            dirty = true;
            invalidateSelf();
        }

        void onContentPreDraw() {
            long now = SystemClock.uptimeMillis();
            if (now - lastCaptureMs >= MIN_CAPTURE_INTERVAL_MS) {
                dirty = true;
                holder.tabBar.invalidate();
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            int w = bounds.width();
            int h = bounds.height();
            if (w <= 0 || h <= 0) return;

            float radius = Math.min(h * 0.5f, MessengerUi.dp(context, 28));
            rect.set(bounds);
            clipPath.reset();
            clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW);

            int save = canvas.save();
            canvas.clipPath(clipPath);

            // 1. Live blurred backdrop refraction from sibling content behind the floating bar.
            captureBackdropIfNeeded(w, h);
            if (buffer != null && !buffer.isRecycled()) {
                // Subtle 1.04x optical magnification for liquid lens depth.
                float zoomX = w * 0.02f;
                float zoomY = h * 0.02f;
                RectF dst = new RectF(
                    bounds.left - zoomX,
                    bounds.top - zoomY,
                    bounds.right + zoomX,
                    bounds.bottom + zoomY
                );
                canvas.drawBitmap(buffer, null, dst, bitmapPaint);
            }

            // 2. Frosted translucent glass fill (adaptive light / dark — airy transparency so floating backdrop shows through).
            int[] bodyColors = darkMode
                ? new int[]{0xA81A2130, 0x9C111622, 0xB00D121C}
                : new int[]{0xB8FFFFFF, 0xA2F3F7FD, 0xB4EBF2FC};
            fillPaint.setShader(new LinearGradient(
                0f, bounds.top, 0f, bounds.bottom,
                bodyColors, new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP
            ));
            canvas.drawRoundRect(rect, radius, radius, fillPaint);

            // 3. Soft Messenger-blue optical ambient tint near top-center.
            tintPaint.setShader(new RadialGradient(
                bounds.exactCenterX(),
                bounds.top + h * 0.12f,
                Math.max(w * 0.55f, h * 1.4f),
                darkMode ? 0x240084FF : 0x160084FF,
                0x000084FF,
                Shader.TileMode.CLAMP
            ));
            canvas.drawRoundRect(rect, radius, radius, tintPaint);

            // 4. Upper specular liquid sheen.
            sheenPaint.setShader(new LinearGradient(
                0f, bounds.top, 0f, bounds.top + h * 0.48f,
                darkMode ? 0x26FFFFFF : 0x62FFFFFF,
                0x00FFFFFF,
                Shader.TileMode.CLAMP
            ));
            canvas.drawRoundRect(rect, radius, radius, sheenPaint);

            canvas.restoreToCount(save);
        }

        private void captureBackdropIfNeeded(int w, int h) {
            if (!dirty || capturing) return;
            View content = holder.contentView != null ? holder.contentView.get() : null;
            if (content == null || content.getWidth() <= 0 || content.getHeight() <= 0) return;

            int bw = Math.max(8, Math.round(w * BACKDROP_SCALE));
            int bh = Math.max(8, Math.round(h * BACKDROP_SCALE));
            if (buffer == null || buffer.getWidth() != bw || buffer.getHeight() != bh) {
                if (buffer != null) buffer.recycle();
                buffer = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                bufferCanvas = new Canvas(buffer);
                blurPixels = new int[bw * bh];
                blurTemp = new int[bw * bh];
            }

            capturing = true;
            try {
                holder.tabBar.getLocationInWindow(barLoc);
                content.getLocationInWindow(contentLoc);
                float dx = contentLoc[0] - barLoc[0];
                float dy = contentLoc[1] - barLoc[1];

                buffer.eraseColor(darkMode ? 0xFF0E1117 : 0xFFF4F6FA);
                int save = bufferCanvas.save();
                bufferCanvas.scale(BACKDROP_SCALE, BACKDROP_SCALE);
                bufferCanvas.translate(dx, dy);
                content.draw(bufferCanvas);
                bufferCanvas.restoreToCount(save);

                boxBlur(buffer, bw, bh, 4);
                dirty = false;
                lastCaptureMs = SystemClock.uptimeMillis();
            } catch (Throwable ignored) {
                // Keep UI completely safe if sibling view cannot be software-drawn.
                dirty = false;
            } finally {
                capturing = false;
            }
        }

        private void boxBlur(Bitmap bmp, int w, int h, int radius) {
            if (blurPixels == null || blurTemp == null || blurPixels.length < w * h) return;
            bmp.getPixels(blurPixels, 0, w, 0, 0, w, h);
            int div = radius * 2 + 1;

            // Two separable horizontal + vertical passes approximate a smooth Gaussian blur.
            for (int pass = 0; pass < 2; pass++) {
                // Horizontal pass
                for (int y = 0; y < h; y++) {
                    int row = y * w;
                    int rSum = 0, gSum = 0, bSum = 0;
                    for (int i = -radius; i <= radius; i++) {
                        int c = blurPixels[row + clamp(i, 0, w - 1)];
                        rSum += (c >> 16) & 0xFF;
                        gSum += (c >> 8) & 0xFF;
                        bSum += c & 0xFF;
                    }
                    for (int x = 0; x < w; x++) {
                        blurTemp[row + x] = 0xFF000000
                            | ((rSum / div) << 16)
                            | ((gSum / div) << 8)
                            | (bSum / div);
                        int outC = blurPixels[row + clamp(x - radius, 0, w - 1)];
                        int inC = blurPixels[row + clamp(x + radius + 1, 0, w - 1)];
                        rSum += ((inC >> 16) & 0xFF) - ((outC >> 16) & 0xFF);
                        gSum += ((inC >> 8) & 0xFF) - ((outC >> 8) & 0xFF);
                        bSum += (inC & 0xFF) - (outC & 0xFF);
                    }
                }
                // Vertical pass
                for (int x = 0; x < w; x++) {
                    int rSum = 0, gSum = 0, bSum = 0;
                    for (int i = -radius; i <= radius; i++) {
                        int c = blurTemp[clamp(i, 0, h - 1) * w + x];
                        rSum += (c >> 16) & 0xFF;
                        gSum += (c >> 8) & 0xFF;
                        bSum += c & 0xFF;
                    }
                    for (int y = 0; y < h; y++) {
                        blurPixels[y * w + x] = 0xFF000000
                            | ((rSum / div) << 16)
                            | ((gSum / div) << 8)
                            | (bSum / div);
                        int outC = blurTemp[clamp(y - radius, 0, h - 1) * w + x];
                        int inC = blurTemp[clamp(y + radius + 1, 0, h - 1) * w + x];
                        rSum += ((inC >> 16) & 0xFF) - ((outC >> 16) & 0xFF);
                        gSum += ((inC >> 8) & 0xFF) - ((outC >> 8) & 0xFF);
                        bSum += (inC & 0xFF) - (outC & 0xFF);
                    }
                }
            }
            Arrays.fill(blurTemp, 0);
            bmp.setPixels(blurPixels, 0, w, 0, 0, w, h);
        }

        private static int clamp(int val, int min, int max) {
            return val < min ? min : (Math.min(val, max));
        }

        @Override
        public void setAlpha(int alpha) { }

        @Override
        public void setColorFilter(ColorFilter colorFilter) { }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Directional Fresnel specular rim overlay drawn crisply on top of the Liquid Glass pill or
     * chat preview card without affecting touch events or child layout.
     */
    private static final class GlassRimDrawable extends Drawable {
        private final Context context;
        private final boolean isPill;
        private final Paint outerRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint innerRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private boolean darkMode;

        GlassRimDrawable(Context context, boolean isPill) {
            this.context = context;
            this.isPill = isPill;
            outerRimPaint.setStyle(Paint.Style.STROKE);
            innerRimPaint.setStyle(Paint.Style.STROKE);
        }

        void setDarkMode(boolean dark) {
            if (this.darkMode != dark) {
                this.darkMode = dark;
                invalidateSelf();
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            int w = bounds.width();
            int h = bounds.height();
            if (w <= 0 || h <= 0) return;

            float stroke = Math.max(1.2f, MessengerUi.dp(context, 1.15f));
            float half = stroke * 0.5f;
            float radius = isPill
                ? Math.min(h * 0.5f, MessengerUi.dp(context, 28))
                : MessengerUi.dp(context, 24);

            rect.set(bounds.left + half, bounds.top + half, bounds.right - half, bounds.bottom - half);
            outerRimPaint.setStrokeWidth(stroke);
            int[] rimColors = darkMode
                ? new int[]{0x5CFFFFFF, 0x1E9CCBFF, 0x14FFFFFF, 0x380084FF}
                : new int[]{0xE8FFFFFF, 0x64FFFFFF, 0x260058B8, 0x4CFFFFFF};
            outerRimPaint.setShader(new LinearGradient(
                0f, bounds.top, 0f, bounds.bottom,
                rimColors, new float[]{0f, 0.28f, 0.76f, 1f}, Shader.TileMode.CLAMP
            ));
            canvas.drawRoundRect(rect, radius, radius, outerRimPaint);

            // Subtle inner micro-highlight for physical glass thickness.
            float inset = stroke * 1.4f;
            rect.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset);
            innerRimPaint.setStrokeWidth(Math.max(0.8f, stroke * 0.65f));
            innerRimPaint.setShader(new LinearGradient(
                0f, bounds.top, 0f, bounds.top + h * 0.45f,
                darkMode ? 0x22FFFFFF : 0x55FFFFFF,
                0x00FFFFFF,
                Shader.TileMode.CLAMP
            ));
            canvas.drawRoundRect(rect, Math.max(0f, radius - inset), Math.max(0f, radius - inset), innerRimPaint);
        }

        @Override
        public void setAlpha(int alpha) { }

        @Override
        public void setColorFilter(ColorFilter colorFilter) { }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
