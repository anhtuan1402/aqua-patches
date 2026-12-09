package app.aquamorphe.extension.zalo.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import app.aquamorphe.extension.zalo.settings.AquaMorphePrefs;

/**
 * Applies a floating translucent Liquid Glass effect to Zalo's bottom navigation bar
 * ({@code CustomMainTab}) with live blurred backdrop refraction, specular rim highlights,
 * and a fluid active-tab droplet synced to swipe and tap transitions.
 */
@SuppressWarnings("unused")
public final class LiquidGlassNavBar {
    private static final String TAG = "AquaMorpheLiquidGlass";
    private static final int HOLDER_TAG = 0x7E5A6101;
    private static final float BACKDROP_SCALE = 1f / 6f;
    private static final long MIN_CAPTURE_INTERVAL_MS = 24L;

    private static final Set<View> ACTIVE_TABS = Collections.synchronizedSet(
        Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<View> ACTIVE_FRAMES = Collections.synchronizedSet(
        Collections.newSetFromMap(new WeakHashMap<>()));

    private LiquidGlassNavBar() { }

    public static boolean isEnabled(Context context) {
        return AquaMorphePrefs.bool(
            context,
            AquaMorphePrefs.LIQUID_GLASS_NAV_BAR,
            AquaMorphePrefs.DEFAULT_LIQUID_GLASS_NAV_BAR
        );
    }

    /**
     * Called from {@code MainTabFrameLayout.onMeasure} to decide how much bottom height to reserve
     * below the ViewPager. Returns 0 when Liquid Glass is active so scrollable content flows behind
     * the floating capsule and refracts through the glass.
     */
    public static int pagerBottomReserve(View frameLayout, int tabHeight, int bottomSpacing) {
        if (frameLayout != null) {
            ACTIVE_FRAMES.add(frameLayout);
            if (isEnabled(frameLayout.getContext())) {
                return 0;
            }
        }
        return tabHeight + bottomSpacing;
    }

    /** Called at the end of {@code CustomMainTab.setViewPager(ViewPager)}. */
    public static void attach(View customMainTab, Object viewPager) {
        if (!(customMainTab instanceof RelativeLayout)) return;
        try {
            RelativeLayout tabBar = (RelativeLayout) customMainTab;
            Holder holder = getOrCreateHolder(tabBar);
            if (viewPager instanceof View) {
                holder.pager = new WeakReference<>((View) viewPager);
            }
            ACTIVE_TABS.add(tabBar);
            apply(holder);
        } catch (RuntimeException | LinkageError error) {
            Log.w(TAG, "Unable to attach Liquid Glass nav bar", error);
        }
    }

    /** Called at the end of {@code MainTabView}'s bottom-inset handler. */
    public static void onInsetsApplied(View customMainTab, int bottomInset) {
        if (!(customMainTab instanceof RelativeLayout)) return;
        try {
            RelativeLayout tabBar = (RelativeLayout) customMainTab;
            Holder holder = getOrCreateHolder(tabBar);
            holder.bottomInset = Math.max(0, bottomInset);
            ACTIVE_TABS.add(tabBar);
            apply(holder);
        } catch (RuntimeException | LinkageError error) {
            Log.w(TAG, "Unable to update Liquid Glass insets", error);
        }
    }

    /** Called on every frame of {@code CustomMainTab$TabMainView.setProgess(float)}. */
    public static void onTabProgress(View tabMainView, float progress) {
        if (tabMainView == null) return;
        try {
            if (!(tabMainView.getParent() instanceof LinearLayout)) return;
            LinearLayout strip = (LinearLayout) tabMainView.getParent();
            if (!(strip.getParent() instanceof RelativeLayout)) return;
            RelativeLayout tabBar = (RelativeLayout) strip.getParent();
            Object tag = tabBar.getTag(HOLDER_TAG);
            if (!(tag instanceof Holder)) return;
            Holder holder = (Holder) tag;
            if (holder.surfaceView != null && holder.applied) {
                int index = strip.indexOfChild(tabMainView);
                if (index >= 0) {
                    holder.surfaceView.setTabProgress(index, strip.getChildCount(), progress);
                }
            }
        } catch (RuntimeException ignored) {
            // Keep tab animations crash-free.
        }
    }

    /** Called when the Liquid Glass toggle changes in AquaMorphe Settings. */
    public static void refreshAll() {
        synchronized (ACTIVE_TABS) {
            for (View tab : ACTIVE_TABS) {
                if (tab == null) continue;
                tab.post(() -> {
                    Object tag = tab.getTag(HOLDER_TAG);
                    if (tag instanceof Holder) {
                        apply((Holder) tag);
                    }
                });
            }
        }
        synchronized (ACTIVE_FRAMES) {
            for (View frame : ACTIVE_FRAMES) {
                if (frame != null) frame.post(frame::requestLayout);
            }
        }
    }

    private static Holder getOrCreateHolder(RelativeLayout tabBar) {
        Object existing = tabBar.getTag(HOLDER_TAG);
        if (existing instanceof Holder) return (Holder) existing;

        Holder holder = new Holder(tabBar);
        tabBar.setTag(HOLDER_TAG, holder);

        tabBar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (!holder.applied) return;
            if (r - l != or - ol || b - t != ob - ot) {
                tabBar.invalidateOutline();
                if (holder.surfaceView != null) holder.surfaceView.invalidate();
                if (holder.backdropView != null) holder.backdropView.requestCapture(true);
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
        RelativeLayout tabBar = holder.tabBar;
        Context context = tabBar.getContext();
        boolean enabled = isEnabled(context);
        int originHeight = readOriginHeight(tabBar, dp(context, 56));

        if (!enabled) {
            restoreStock(holder, originHeight);
            return;
        }

        boolean darkMode = ZaloUi.isDarkMode(context, tabBar);
        holder.applied = true;

        ensureGlassLayers(holder);
        holder.surfaceView.setDarkMode(darkMode);
        holder.backdropView.setDarkMode(darkMode);
        holder.backdropView.setVisibility(View.VISIBLE);
        holder.surfaceView.setVisibility(View.VISIBLE);

        if (holder.revealView != null) {
            holder.revealView.setVisibility(View.GONE);
        }

        tabBar.setBackground(null);
        tabBar.setPadding(0, 0, 0, 0);
        tabBar.setElevation(dp(context, 14));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            int shadow = darkMode ? 0x99000000 : 0x3D12305A;
            tabBar.setOutlineAmbientShadowColor(shadow);
            tabBar.setOutlineSpotShadowColor(shadow);
        }
        tabBar.setOutlineProvider(PILL_OUTLINE_PROVIDER);
        tabBar.setClipToOutline(true);

        if (holder.tabStrip != null) {
            int padH = dp(context, 4);
            holder.tabStrip.setPadding(padH, 0, padH, 0);
            holder.tabStrip.setBackground(null);
        }

        int pillHeight = Math.max(originHeight, dp(context, 60));
        int horizontalMargin = dp(context, 14);
        int bottomMargin = holder.bottomInset + dp(context, 10);

        ViewGroup.LayoutParams rawLp = tabBar.getLayoutParams();
        if (rawLp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) rawLp;
            boolean changed = lp.height != pillHeight
                || lp.leftMargin != horizontalMargin
                || lp.rightMargin != horizontalMargin
                || lp.bottomMargin != bottomMargin;
            if (changed) {
                lp.height = pillHeight;
                lp.leftMargin = horizontalMargin;
                lp.rightMargin = horizontalMargin;
                lp.bottomMargin = bottomMargin;
                tabBar.setLayoutParams(lp);
            }
        }

        if (tabBar.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) tabBar.getParent();
            parent.setClipChildren(false);
            parent.setClipToPadding(false);
            if (holder.pager == null || holder.pager.get() == null) {
                int pagerId = context.getResources().getIdentifier("pager", "id", context.getPackageName());
                if (pagerId != 0) {
                    View pager = parent.findViewById(pagerId);
                    if (pager != null) holder.pager = new WeakReference<>(pager);
                }
            }
        }

        attachPreDraw(holder);
        holder.backdropView.requestCapture(true);
        holder.surfaceView.invalidate();
    }

    private static void restoreStock(Holder holder, int originHeight) {
        RelativeLayout tabBar = holder.tabBar;
        holder.applied = false;
        detachPreDraw(holder);

        if (holder.backdropView != null) holder.backdropView.setVisibility(View.GONE);
        if (holder.surfaceView != null) holder.surfaceView.setVisibility(View.GONE);
        if (holder.revealView != null) holder.revealView.setVisibility(holder.origRevealVisibility);

        tabBar.setBackground(holder.origBackground);
        tabBar.setElevation(holder.origElevation);
        tabBar.setOutlineProvider(holder.origOutlineProvider);
        tabBar.setClipToOutline(holder.origClipToOutline);
        tabBar.setPadding(holder.origPadLeft, holder.origPadTop, holder.origPadRight, holder.origPadBottom);

        if (holder.tabStrip != null) {
            holder.tabStrip.setPadding(
                holder.origStripPadLeft, holder.origStripPadTop,
                holder.origStripPadRight, holder.origStripPadBottom
            );
        }

        ViewGroup.LayoutParams rawLp = tabBar.getLayoutParams();
        if (rawLp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) rawLp;
            int stockHeight = originHeight + holder.bottomInset;
            if (lp.height != stockHeight
                || lp.leftMargin != holder.origMarginLeft
                || lp.rightMargin != holder.origMarginRight
                || lp.bottomMargin != holder.origMarginBottom) {
                lp.height = stockHeight;
                lp.leftMargin = holder.origMarginLeft;
                lp.rightMargin = holder.origMarginRight;
                lp.bottomMargin = holder.origMarginBottom;
                tabBar.setLayoutParams(lp);
            }
        }
    }

    private static void ensureGlassLayers(Holder holder) {
        RelativeLayout tabBar = holder.tabBar;
        Context context = tabBar.getContext();
        if (holder.backdropView == null) {
            GlassBackdropView backdrop = new GlassBackdropView(context, holder);
            holder.backdropView = backdrop;
            tabBar.addView(backdrop, 0, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (holder.surfaceView == null) {
            GlassSurfaceView surface = new GlassSurfaceView(context, holder);
            holder.surfaceView = surface;
            int surfaceIndex = tabBar.indexOfChild(holder.backdropView) + 1;
            tabBar.addView(surface, surfaceIndex, new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    private static void attachPreDraw(Holder holder) {
        if (holder.preDrawListener != null) return;
        View target = holder.pager != null ? holder.pager.get() : null;
        if (target == null) target = holder.tabBar;
        ViewTreeObserver observer = target.getViewTreeObserver();
        if (observer == null || !observer.isAlive()) return;
        holder.preDrawTarget = new WeakReference<>(target);
        holder.preDrawListener = () -> {
            if (holder.applied && holder.backdropView != null) {
                holder.backdropView.requestCapture(false);
            }
            return true;
        };
        observer.addOnPreDrawListener(holder.preDrawListener);
    }

    private static void detachPreDraw(Holder holder) {
        if (holder.preDrawListener == null) return;
        View target = holder.preDrawTarget != null ? holder.preDrawTarget.get() : null;
        if (target != null) {
            ViewTreeObserver observer = target.getViewTreeObserver();
            if (observer != null && observer.isAlive()) {
                observer.removeOnPreDrawListener(holder.preDrawListener);
            }
        }
        holder.preDrawListener = null;
        holder.preDrawTarget = null;
    }

    private static int readOriginHeight(RelativeLayout tabBar, int fallback) {
        try {
            Object result = tabBar.getClass().getMethod("getOriginMainTabHeight").invoke(tabBar);
            if (result instanceof Integer && (Integer) result > 0) return (Integer) result;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Fall back to default height.
        }
        return fallback;
    }

    private static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }

    private static float dpf(Context context, float value) {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics());
    }

    private static final ViewOutlineProvider PILL_OUTLINE_PROVIDER = new ViewOutlineProvider() {
        @Override
        public void getOutline(View view, Outline outline) {
            int w = view.getWidth();
            int h = view.getHeight();
            if (w <= 0 || h <= 0) return;
            outline.setRoundRect(0, 0, w, h, h / 2f);
        }
    };

    private static final class Holder {
        final RelativeLayout tabBar;
        final View revealView;
        final LinearLayout tabStrip;
        final Drawable origBackground;
        final float origElevation;
        final boolean origClipToOutline;
        final ViewOutlineProvider origOutlineProvider;
        final int origRevealVisibility;
        final int origPadLeft;
        final int origPadTop;
        final int origPadRight;
        final int origPadBottom;
        final int origStripPadLeft;
        final int origStripPadTop;
        final int origStripPadRight;
        final int origStripPadBottom;
        final int origMarginLeft;
        final int origMarginRight;
        final int origMarginBottom;

        WeakReference<View> pager;
        WeakReference<View> preDrawTarget;
        ViewTreeObserver.OnPreDrawListener preDrawListener;
        GlassBackdropView backdropView;
        GlassSurfaceView surfaceView;
        int bottomInset;
        boolean applied;

        Holder(RelativeLayout tabBar) {
            this.tabBar = tabBar;
            this.origBackground = tabBar.getBackground();
            this.origElevation = tabBar.getElevation();
            this.origClipToOutline = tabBar.getClipToOutline();
            this.origOutlineProvider = tabBar.getOutlineProvider();
            this.origPadLeft = tabBar.getPaddingLeft();
            this.origPadTop = tabBar.getPaddingTop();
            this.origPadRight = tabBar.getPaddingRight();
            this.origPadBottom = tabBar.getPaddingBottom();

            View reveal = null;
            LinearLayout strip = null;
            for (int i = 0; i < tabBar.getChildCount(); i++) {
                View child = tabBar.getChildAt(i);
                if (child instanceof LinearLayout && strip == null) {
                    strip = (LinearLayout) child;
                } else if (reveal == null) {
                    reveal = child;
                }
            }
            this.revealView = reveal;
            this.origRevealVisibility = reveal != null ? reveal.getVisibility() : View.GONE;
            this.tabStrip = strip;
            this.origStripPadLeft = strip != null ? strip.getPaddingLeft() : 0;
            this.origStripPadTop = strip != null ? strip.getPaddingTop() : 0;
            this.origStripPadRight = strip != null ? strip.getPaddingRight() : 0;
            this.origStripPadBottom = strip != null ? strip.getPaddingBottom() : 0;

            ViewGroup.LayoutParams rawLp = tabBar.getLayoutParams();
            if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) rawLp;
                this.origMarginLeft = lp.leftMargin;
                this.origMarginRight = lp.rightMargin;
                this.origMarginBottom = lp.bottomMargin;
            } else {
                this.origMarginLeft = 0;
                this.origMarginRight = 0;
                this.origMarginBottom = 0;
            }
        }
    }

    /**
     * Captures a downscaled live slice of the sibling ViewPager directly behind the floating pill
     * and blurs it (GPU {@link RenderEffect} on API 31+, fast multi-pass box blur on older APIs).
     */
    private static final class GlassBackdropView extends View {
        private final Holder holder;
        private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Rect destRect = new Rect();
        private final int[] tabLoc = new int[2];
        private final int[] pagerLoc = new int[2];
        private Bitmap buffer;
        private Canvas bufferCanvas;
        private int[] blurPixels;
        private int[] blurTemp;
        private boolean capturing;
        private boolean darkMode;
        private long lastCaptureMs;

        GlassBackdropView(Context context, Holder holder) {
            super(context);
            this.holder = holder;
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                float radius = dpf(context, 18f);
                setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
            }
        }

        void setDarkMode(boolean darkMode) {
            this.darkMode = darkMode;
        }

        void requestCapture(boolean force) {
            if (capturing || getVisibility() != VISIBLE) return;
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            long now = SystemClock.uptimeMillis();
            if (!force && now - lastCaptureMs < MIN_CAPTURE_INTERVAL_MS) return;

            View pager = holder.pager != null ? holder.pager.get() : null;
            if (pager == null || pager.getWidth() <= 0 || pager.getHeight() <= 0
                || pager.getVisibility() != VISIBLE) return;

            int bw = Math.max(12, Math.round(w * BACKDROP_SCALE));
            int bh = Math.max(8, Math.round(h * BACKDROP_SCALE));
            if (buffer == null || buffer.getWidth() != bw || buffer.getHeight() != bh) {
                buffer = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                bufferCanvas = new Canvas(buffer);
            }

            lastCaptureMs = now;
            capturing = true;
            try {
                getLocationInWindow(tabLoc);
                pager.getLocationInWindow(pagerLoc);
                float dx = tabLoc[0] - pagerLoc[0];
                float dy = tabLoc[1] - pagerLoc[1];

                buffer.eraseColor(darkMode ? 0xFF14171D : 0xFFF2F5FA);
                int save = bufferCanvas.save();
                bufferCanvas.scale(BACKDROP_SCALE, BACKDROP_SCALE);
                bufferCanvas.translate(-dx, -dy);
                pager.draw(bufferCanvas);
                bufferCanvas.restoreToCount(save);

                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    fastBlur(buffer, 4);
                }
                invalidate();
            } catch (Throwable ignored) {
                // Hardware-only video surfaces or mid-layout frames gracefully fall back to frosted tint.
            } finally {
                capturing = false;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (buffer != null) {
                destRect.set(0, 0, getWidth(), getHeight());
                canvas.drawBitmap(buffer, null, destRect, bitmapPaint);
            }
        }

        private void fastBlur(Bitmap bmp, int radius) {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int len = w * h;
            if (blurPixels == null || blurPixels.length < len) {
                blurPixels = new int[len];
                blurTemp = new int[len];
            }
            bmp.getPixels(blurPixels, 0, w, 0, 0, w, h);
            int div = radius * 2 + 1;
            for (int pass = 0; pass < 2; pass++) {
                // Horizontal pass
                for (int y = 0; y < h; y++) {
                    int row = y * w;
                    int rSum = 0, gSum = 0, bSum = 0;
                    for (int k = -radius; k <= radius; k++) {
                        int px = blurPixels[row + clamp(k, 0, w - 1)];
                        rSum += (px >> 16) & 0xFF;
                        gSum += (px >> 8) & 0xFF;
                        bSum += px & 0xFF;
                    }
                    for (int x = 0; x < w; x++) {
                        blurTemp[row + x] = 0xFF000000
                            | ((rSum / div) << 16)
                            | ((gSum / div) << 8)
                            | (bSum / div);
                        int out = blurPixels[row + clamp(x - radius, 0, w - 1)];
                        int in = blurPixels[row + clamp(x + radius + 1, 0, w - 1)];
                        rSum += ((in >> 16) & 0xFF) - ((out >> 16) & 0xFF);
                        gSum += ((in >> 8) & 0xFF) - ((out >> 8) & 0xFF);
                        bSum += (in & 0xFF) - (out & 0xFF);
                    }
                }
                // Vertical pass
                for (int x = 0; x < w; x++) {
                    int rSum = 0, gSum = 0, bSum = 0;
                    for (int k = -radius; k <= radius; k++) {
                        int px = blurTemp[clamp(k, 0, h - 1) * w + x];
                        rSum += (px >> 16) & 0xFF;
                        gSum += (px >> 8) & 0xFF;
                        bSum += px & 0xFF;
                    }
                    for (int y = 0; y < h; y++) {
                        blurPixels[y * w + x] = 0xFF000000
                            | ((rSum / div) << 16)
                            | ((gSum / div) << 8)
                            | (bSum / div);
                        int out = blurTemp[clamp(y - radius, 0, h - 1) * w + x];
                        int in = blurTemp[clamp(y + radius + 1, 0, h - 1) * w + x];
                        rSum += ((in >> 16) & 0xFF) - ((out >> 16) & 0xFF);
                        gSum += ((in >> 8) & 0xFF) - ((out >> 8) & 0xFF);
                        bSum += (in & 0xFF) - (out & 0xFF);
                    }
                }
            }
            bmp.setPixels(blurPixels, 0, w, 0, 0, w, h);
        }

        private static int clamp(int value, int min, int max) {
            return Math.max(min, Math.min(max, value));
        }
    }

    /**
     * Draws the crisp Liquid Glass material layer above the blurred backdrop and below the tab icons:
     * translucent frosted tint, curved top specular highlight, sliding liquid active-tab lens,
     * and luminous prismatic capsule rim border.
     */
    private static final class GlassSurfaceView extends View {
        private final Holder holder;
        private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dropletPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dropletRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint innerHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF pillRect = new RectF();
        private final RectF sheenRect = new RectF();
        private final RectF dropletRect = new RectF();
        private final RectF borderRect = new RectF();

        private float[] tabProgress = new float[0];
        private boolean darkMode;
        private int cachedW = -1;
        private int cachedH = -1;
        private boolean cachedDark;

        GlassSurfaceView(Context context, Holder holder) {
            super(context);
            this.holder = holder;
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(dpf(context, 1.25f));
            innerHighlightPaint.setStyle(Paint.Style.STROKE);
            innerHighlightPaint.setStrokeWidth(dpf(context, 1f));
            dropletRimPaint.setStyle(Paint.Style.STROKE);
            dropletRimPaint.setStrokeWidth(dpf(context, 1f));
        }

        void setDarkMode(boolean darkMode) {
            if (this.darkMode != darkMode) {
                this.darkMode = darkMode;
                cachedW = -1;
                invalidate();
            }
        }

        void setTabProgress(int index, int count, float progress) {
            if (count <= 0 || index < 0 || index >= count) return;
            if (tabProgress.length != count) {
                tabProgress = new float[count];
                Arrays.fill(tabProgress, 0f);
            }
            float clamped = Math.max(0f, Math.min(1f, progress));
            if (Math.abs(tabProgress[index] - clamped) > 0.001f) {
                tabProgress[index] = clamped;
                invalidate();
            }
        }

        private void ensureShaders(int w, int h) {
            if (cachedW == w && cachedH == h && cachedDark == darkMode) return;
            cachedW = w;
            cachedH = h;
            cachedDark = darkMode;

            if (darkMode) {
                tintPaint.setShader(new LinearGradient(
                    0f, 0f, 0f, h,
                    new int[]{0x9E262B35, 0x8C171B22, 0x9912161C},
                    new float[]{0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP
                ));
                sheenPaint.setShader(new LinearGradient(
                    0f, 0f, 0f, h * 0.52f,
                    0x2EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP
                ));
                borderPaint.setShader(new LinearGradient(
                    0f, 0f, w * 0.15f, h,
                    new int[]{0x6EFFFFFF, 0x26FFFFFF, 0x42FFFFFF},
                    new float[]{0f, 0.55f, 1f},
                    Shader.TileMode.CLAMP
                ));
                innerHighlightPaint.setShader(new LinearGradient(
                    0f, 0f, 0f, h,
                    0x24FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP
                ));
            } else {
                tintPaint.setShader(new LinearGradient(
                    0f, 0f, 0f, h,
                    new int[]{0xB8FFFFFF, 0x9CF3F7FD, 0xABEAF0FA},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP
                ));
                sheenPaint.setShader(new LinearGradient(
                    0f, 0f, 0f, h * 0.48f,
                    0x6EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP
                ));
                borderPaint.setShader(new LinearGradient(
                    0f, 0f, w * 0.15f, h,
                    new int[]{0xF2FFFFFF, 0x70FFFFFF, 0xA6D6E4FF},
                    new float[]{0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP
                ));
                innerHighlightPaint.setShader(new LinearGradient(
                    0f, 0f, 0f, h,
                    0x80FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP
                ));
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            ensureShaders(w, h);
            float radius = h / 2f;

            // 1. Translucent frosted glass base
            pillRect.set(0f, 0f, w, h);
            canvas.drawRoundRect(pillRect, radius, radius, tintPaint);

            // 2. Curved liquid top specular reflection
            float sheenInset = dpf(getContext(), 2f);
            sheenRect.set(sheenInset, sheenInset * 0.5f, w - sheenInset, h * 0.52f);
            canvas.drawRoundRect(sheenRect, radius, radius, sheenPaint);

            // 3. Sliding refractive liquid droplet behind active tab
            drawActiveDroplet(canvas, w, h);

            // 4. Inner glass bevel + outer prismatic rim highlight
            float halfStroke = borderPaint.getStrokeWidth() / 2f;
            borderRect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke);
            canvas.drawRoundRect(borderRect, radius - halfStroke, radius - halfStroke, borderPaint);

            float bevel = halfStroke + dpf(getContext(), 1.1f);
            borderRect.set(bevel, bevel, w - bevel, h - bevel);
            canvas.drawRoundRect(borderRect, radius - bevel, radius - bevel, innerHighlightPaint);
        }

        private void drawActiveDroplet(Canvas canvas, int w, int h) {
            LinearLayout strip = holder.tabStrip;
            if (strip == null || strip.getChildCount() == 0) return;
            int count = strip.getChildCount();

            float totalWeight = 0f;
            float weightedLeft = 0f;
            float weightedRight = 0f;
            float maxWeight = 0f;
            int stripOffset = strip.getLeft();

            if (tabProgress.length == count) {
                for (int i = 0; i < count; i++) {
                    float weight = tabProgress[i];
                    if (weight <= 0.001f) continue;
                    View tab = strip.getChildAt(i);
                    if (tab == null || tab.getWidth() <= 0) continue;
                    totalWeight += weight;
                    weightedLeft += (stripOffset + tab.getLeft()) * weight;
                    weightedRight += (stripOffset + tab.getRight()) * weight;
                    if (weight > maxWeight) maxWeight = weight;
                }
            }

            float left;
            float right;
            if (totalWeight > 0.01f) {
                left = weightedLeft / totalWeight;
                right = weightedRight / totalWeight;
            } else {
                // Initial frame before first setProgess callback: highlight first tab.
                View first = strip.getChildAt(0);
                if (first == null || first.getWidth() <= 0) return;
                left = stripOffset + first.getLeft();
                right = stripOffset + first.getRight();
                maxWeight = 1f;
            }

            // Organic liquid elongation while sliding between tabs (peaks at mid-transition).
            float transitionFactor = (float) Math.sin(Math.PI * Math.max(0f, Math.min(1f, maxWeight)));
            float liquidStretch = transitionFactor * dpf(getContext(), 6f);
            float insetH = dpf(getContext(), 4f);
            float insetV = dpf(getContext(), 5f);

            float dl = Math.max(insetV, left + insetH - liquidStretch);
            float dr = Math.min(w - insetV, right - insetH + liquidStretch);
            if (dr - dl < dpf(getContext(), 20f)) return;

            dropletRect.set(dl, insetV, dr, h - insetV);
            float dradius = dropletRect.height() / 2f;

            if (darkMode) {
                dropletPaint.setShader(new LinearGradient(
                    0f, dropletRect.top, 0f, dropletRect.bottom,
                    new int[]{0x40FFFFFF, 0x243D8BFF, 0x1AFFFFFF},
                    new float[]{0f, 0.55f, 1f},
                    Shader.TileMode.CLAMP
                ));
                dropletRimPaint.setShader(new LinearGradient(
                    0f, dropletRect.top, 0f, dropletRect.bottom,
                    0x70FFFFFF, 0x18FFFFFF, Shader.TileMode.CLAMP
                ));
            } else {
                dropletPaint.setShader(new LinearGradient(
                    0f, dropletRect.top, 0f, dropletRect.bottom,
                    new int[]{0xCCFFFFFF, 0x420068FF, 0x260068FF},
                    new float[]{0f, 0.58f, 1f},
                    Shader.TileMode.CLAMP
                ));
                dropletRimPaint.setShader(new LinearGradient(
                    0f, dropletRect.top, 0f, dropletRect.bottom,
                    0xEBFFFFFF, 0x450068FF, Shader.TileMode.CLAMP
                ));
            }

            canvas.drawRoundRect(dropletRect, dradius, dradius, dropletPaint);
            canvas.drawRoundRect(dropletRect, dradius, dradius, dropletRimPaint);
        }
    }
}
