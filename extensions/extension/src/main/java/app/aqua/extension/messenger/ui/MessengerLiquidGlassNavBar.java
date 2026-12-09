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
    private static final int CONTAINER_TAG = 0x7E5A7203;
    private static final float BACKDROP_SCALE = 0.25f;
    private static final long MIN_CAPTURE_INTERVAL_MS = 28L;

    private static final Set<View> ACTIVE_BARS = Collections.synchronizedSet(
        Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<View> ACTIVE_TARGETS = Collections.synchronizedSet(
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

    /**
     * Called when Messenger's floating tab-bar container attaches to window. The container itself is
     * a full-width transparent ViewGroup; the glass is applied to its real children (tab pill and
     * optional floating side button) instead of the whole container.
     */
    public static void attachTabBar(View container) {
        if (container == null) return;
        try {
            ACTIVE_BARS.add(container);
            if (container.getTag(CONTAINER_TAG) == null) {
                container.setTag(CONTAINER_TAG, Boolean.TRUE);
                final boolean[] posted = {false};
                container.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                    if (posted[0]) return;
                    posted[0] = true;
                    v.post(() -> {
                        posted[0] = false;
                        resolveAndApply(v);
                    });
                });
                container.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        v.post(() -> resolveAndApply(v));
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        if (v instanceof ViewGroup) {
                            ViewGroup g = (ViewGroup) v;
                            for (int i = 0; i < g.getChildCount(); i++) {
                                Object tag = g.getChildAt(i).getTag(HOLDER_TAG);
                                if (tag instanceof Holder) detachPreDraw((Holder) tag);
                            }
                        }
                    }
                });
            }
            resolveAndApply(container);
        } catch (Throwable failure) {
            Log.w(TAG, "Unable to attach Liquid Glass to tab bar", failure);
        }
    }

    private static void resolveAndApply(View container) {
        try {
            Context ctx = container.getContext();
            boolean enabled = isEnabled(ctx);
            java.util.List<View> targets = new java.util.ArrayList<>();
            if (enabled) collectTargets(container, targets);

            // Restore any previously glassed target belonging to this container that is no longer active.
            synchronized (ACTIVE_TARGETS) {
                for (View prev : new java.util.ArrayList<>(ACTIVE_TARGETS)) {
                    if (prev == null || targets.contains(prev)) continue;
                    Object tag = prev.getTag(HOLDER_TAG);
                    if (tag instanceof Holder) {
                        Holder h = (Holder) tag;
                        View owner = h.container != null ? h.container.get() : null;
                        if ((owner == container || !enabled) && h.applied) {
                            restoreStock(h);
                        }
                    }
                }
            }

            for (View target : targets) {
                ACTIVE_TARGETS.add(target);
                Holder holder = getOrCreateHolder(target);
                holder.container = new WeakReference<>(container);
                apply(holder);
            }
        } catch (Throwable failure) {
            Log.w(TAG, "Unable to resolve Liquid Glass targets", failure);
        }
    }

    private static void collectTargets(View container, java.util.List<View> out) {
        Context ctx = container.getContext();
        if (!(container instanceof ViewGroup)) {
            out.add(container);
            return;
        }
        ViewGroup group = (ViewGroup) container;
        int cw = group.getWidth();
        int ch = group.getHeight();
        if (cw <= 0 || ch <= 0) return;

        int minPillH = MessengerUi.dp(ctx, 38);
        int maxPillH = MessengerUi.dp(ctx, 84);
        View pill = null;
        for (int i = 0; i < group.getChildCount(); i++) {
            View c = group.getChildAt(i);
            if (c == null || c.getVisibility() != View.VISIBLE) continue;
            int w = c.getWidth();
            int h = c.getHeight();
            if (h >= minPillH && h <= maxPillH && w >= cw * 0.34f) {
                if (pill == null || w > pill.getWidth()) pill = c;
            }
        }
        if (pill == null) {
            // Not the split pill + floating-button structure: treat whole bar as one capsule.
            if (ch <= MessengerUi.dp(ctx, 118)) out.add(container);
            return;
        }
        out.add(pill);

        int minSide = MessengerUi.dp(ctx, 32);
        int maxSide = MessengerUi.dp(ctx, 88);
        View bestSide = null;
        for (int i = 0; i < group.getChildCount(); i++) {
            View c = group.getChildAt(i);
            if (c == null || c == pill || c.getVisibility() != View.VISIBLE) continue;
            if (c.getAlpha() < 0.05f) continue;
            int w = c.getWidth();
            int h = c.getHeight();
            if (w < minSide || h < minSide || w > maxSide || h > maxSide) continue;
            // Skip empty animation overlay wrappers (6Hk) that have no children and no background.
            if (c instanceof ViewGroup && ((ViewGroup) c).getChildCount() == 0 && c.getBackground() == null) {
                continue;
            }
            // Prefer the actual interactive/populated floating button over overlay shells.
            if (bestSide == null || (c instanceof ViewGroup && ((ViewGroup) c).getChildCount() > 0)) {
                bestSide = c;
            }
        }
        if (bestSide != null) {
            View visual = unwrapSinglePaddedChild(bestSide, minSide);
            out.add(visual);
        }
    }

    private static View unwrapSinglePaddedChild(View view, int minSide) {
        View cur = view;
        for (int depth = 0; depth < 3 && cur instanceof ViewGroup; depth++) {
            ViewGroup vg = (ViewGroup) cur;
            View single = null;
            int visibleCount = 0;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View ch = vg.getChildAt(i);
                if (ch != null && ch.getVisibility() == View.VISIBLE) {
                    visibleCount++;
                    single = ch;
                }
            }
            if (visibleCount == 1 && single != null
                && single.getWidth() >= minSide && single.getHeight() >= minSide
                && (single.getWidth() < cur.getWidth() || single.getHeight() < cur.getHeight())) {
                cur = single;
            } else {
                break;
            }
        }
        return cur;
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
                bar.post(() -> resolveAndApply(bar));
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
        // Skip fallback scan when Messenger's direct floating tab bar is already attached in this window.
        View rootWindow = root.getRootView();
        synchronized (ACTIVE_BARS) {
            for (View bar : ACTIVE_BARS) {
                if (bar != null && bar.isAttachedToWindow() && bar.getRootView() == rootWindow) {
                    resolveAndApply(bar);
                    return;
                }
            }
        }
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
            if (child.getTag(CONTAINER_TAG) != null || child.getTag(HOLDER_TAG) instanceof Holder) {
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

        // Locate the content view behind the bar (sibling of the container) for live backdrop blur.
        View container = holder.container != null ? holder.container.get() : null;
        if (container == null) container = tabBar;
        if (container.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) container.getParent();
            parent.setClipChildren(false);
            parent.setClipToPadding(false);
            View content = findBackdropContent(parent, container);
            if (content == null && parent.getParent() instanceof ViewGroup) {
                content = findBackdropContent((ViewGroup) parent.getParent(), parent);
            }
            if (content != null) {
                holder.contentView = new WeakReference<>(content);
            }
        }
        if (container instanceof ViewGroup) {
            ((ViewGroup) container).setClipChildren(false);
            ((ViewGroup) container).setClipToPadding(false);
        }

        if (holder.glassDrawable == null) {
            holder.glassDrawable = new LiquidGlassDrawable(ctx, holder);
        }
        holder.glassDrawable.setDarkMode(dark);
        if (tabBar.getBackground() != holder.glassDrawable) {
            tabBar.setBackground(holder.glassDrawable);
        }

        // Add subtle top specular rim overlay so glass reflections sit cleanly above content edges.
        if (holder.rimOverlay == null) {
            holder.rimOverlay = new GlassRimDrawable(ctx, true);
        }
        holder.rimOverlay.setDarkMode(dark);
        holder.rimOverlay.setBounds(0, 0, tabBar.getWidth(), tabBar.getHeight());
        tabBar.getOverlay().remove(holder.rimOverlay);
        tabBar.getOverlay().add(holder.rimOverlay);

        // Capsule / circle geometry + soft shadow. Layout params stay untouched.
        tabBar.setOutlineProvider(PILL_OUTLINE);
        tabBar.setClipToOutline(true);
        float wantedElevation = Math.max(holder.origElevation, MessengerUi.dp(ctx, 10));
        if (tabBar.getElevation() != wantedElevation) tabBar.setElevation(wantedElevation);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            tabBar.setOutlineAmbientShadowColor(dark ? 0xB3000000 : 0x2E002855);
            tabBar.setOutlineSpotShadowColor(dark ? 0xD9000000 : 0x48002855);
        }

        // Suppress opaque stock pill fill drawn inside Messenger's tab pill (4PW.onDraw draws
        // the solid GradientDrawable pill slab, while drawChild still draws active indicator + icons)
        // and clear opaque background helper views (4PU InsetDrawable) so our glass shines through.
        suppressStockOpaquePillFill(holder, tabBar);

        attachPreDraw(holder);
        holder.glassDrawable.markDirty();
        tabBar.invalidateOutline();
        tabBar.invalidate();
    }

    private static void suppressStockOpaquePillFill(Holder holder, View tabBar) {
        if (!(tabBar instanceof ViewGroup)) return;
        ViewGroup vg = (ViewGroup) tabBar;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (child instanceof ViewGroup) {
                ViewGroup inner = (ViewGroup) child;
                if (!inner.willNotDraw() && inner.getChildCount() > 0) {
                    if (holder.suppressedDrawChild == null) {
                        holder.suppressedDrawChild = new WeakReference<>(inner);
                    }
                    inner.setWillNotDraw(true);
                }
                for (int j = 0; j < inner.getChildCount(); j++) {
                    View leaf = inner.getChildAt(j);
                    if (leaf != null && !(leaf instanceof ViewGroup) && leaf.getBackground() != null) {
                        if (holder.clearedBgView == null) {
                            holder.clearedBgView = new WeakReference<>(leaf);
                            holder.clearedBgOrig = leaf.getBackground();
                        }
                        leaf.setBackground(null);
                    }
                }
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
        if (tabBar.getBackground() == holder.glassDrawable) {
            tabBar.setBackground(holder.origBackground);
        }
        View suppressed = holder.suppressedDrawChild != null ? holder.suppressedDrawChild.get() : null;
        if (suppressed != null) {
            suppressed.setWillNotDraw(false);
        }
        View cleared = holder.clearedBgView != null ? holder.clearedBgView.get() : null;
        if (cleared != null && holder.clearedBgOrig != null && cleared.getBackground() == null) {
            cleared.setBackground(holder.clearedBgOrig);
        }
        tabBar.setElevation(holder.origElevation);
        tabBar.setOutlineProvider(holder.origOutlineProvider);
        tabBar.setClipToOutline(holder.origClipToOutline);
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
            outline.setRoundRect(0, 0, w, h, Math.min(w, h) * 0.5f);
        }
    };

    private static final class Holder {
        final View tabBar;
        final Drawable origBackground;
        final float origElevation;
        final boolean origClipToOutline;
        final ViewOutlineProvider origOutlineProvider;

        WeakReference<View> container;
        WeakReference<View> contentView;
        WeakReference<View> preDrawTarget;
        WeakReference<View> suppressedDrawChild;
        WeakReference<View> clearedBgView;
        Drawable clearedBgOrig;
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

            float radius = Math.min(w, h) * 0.5f;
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
                ? Math.min(w, h) * 0.5f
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
