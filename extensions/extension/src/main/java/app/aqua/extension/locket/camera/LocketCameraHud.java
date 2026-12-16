package app.aqua.extension.locket.camera;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.concurrent.Future;

import app.aqua.extension.locket.settings.LocketSettings;
import app.aqua.extension.locket.settings.LocketSettingsPage;

/**
 * iOS-inspired Camera HUD for Locket 2.4.1:
 * - Mounted on android.R.id.content aligned to PreviewView's live window bounds so
 *   Locket's Compose UI layers never cover or wipe out custom HUD controls.
 * - Top-center Timer pill (Off / 3s / 5s / 10s)
 * - Top-right Lens / Zoom switcher (0.5x / 1x / 2x / 3x / 5x)
 * - Bottom-right collapsed floating button (never overlaps Photo/Video toggle)
 * - Expandable inline retro camera-icon carousel (✕ | [cameras...] | 🎞)
 * - Dark Bottom Sheet drawer ("Kho Filter & Photobooth") with visual frame thumbnails
 */
@SuppressWarnings("unused")
public final class LocketCameraHud {

    private static final Object HUD_ROOT_TAG = new Object();
    private static final Object HUD_TAG = new Object();
    private static final Object TIMER_TAG = new Object();
    private static final Object ZOOM_TAG = new Object();
    private static final Object COUNTDOWN_TAG = new Object();
    private static final Object GRID_TAG = new Object();
    private static final Object TINT_TAG = new Object();
    private static final int OBSERVER_TAG_KEY = 0x51A07E01;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> installedActivity = new WeakReference<>(null);
    private static WeakReference<Object> zoomControllerRef = new WeakReference<>(null);
    private static boolean carouselExpanded;
    private static boolean refreshScheduled;
    private static float activeZoomRatio = 1.0f;
    private static String lastTimerState;
    private static String lastZoomState;
    private static String lastHudState;

    // Retro camera body colors for the inline carousel icons
    private static final int[] CAMERA_BODY_COLORS = {
        0xFFF2F2F5, // Original (White)
        0xFFFFD166, // Kodak Gold
        0xFF2B6CB0, // Fuji Classic
        0xFF232328, // Noir B&W
        0xFFF4A261, // Golden Hour
        0xFF4A6FA5, // Blue Hour
        0xFFF48FB1, // CCD / Y2K (Pink)
        0xFFE8D5F2, // Soft Glow
        0xFF1E293B, // Fisheye
        0xFF3A3A40, // Leica M6
        0xFF4CAF50, // FunSaver
        0xFFEDE7DC, // Polaroid
        0xFFB2DFDB, // Instax
        0xFFE0A96D, // Portra
        0xFF264653, // CineStill
        0xFF6D4C41, // Super 8
        0xFF37474F, // VHS
    };

    private LocketCameraHud() { }

    public static void install(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        installedActivity = new WeakReference<>(activity);
        attachObserver(activity);
        MAIN.postDelayed(() -> refreshHud(activity), 400L);
        MAIN.postDelayed(() -> refreshHud(activity), 1200L);
        MAIN.postDelayed(() -> refreshHud(activity), 2400L);
    }

    public static void onResume(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        installedActivity = new WeakReference<>(activity);
        attachObserver(activity);
        MAIN.postDelayed(() -> refreshHud(activity), 250L);
        MAIN.postDelayed(() -> refreshHud(activity), 900L);
    }

    public static void collapseCarousel() {
        carouselExpanded = false;
        lastHudState = null;
    }

    public static void registerZoomController(Object controller) {
        if (controller != null) {
            zoomControllerRef = new WeakReference<>(controller);
        }
    }

    private static void attachObserver(Activity activity) {
        View content = activity.findViewById(android.R.id.content);
        if (!(content instanceof ViewGroup)) return;
        if (content.getTag(OBSERVER_TAG_KEY) != null) return;
        content.setTag(OBSERVER_TAG_KEY, Boolean.TRUE);
        ViewTreeObserver vto = content.getViewTreeObserver();
        vto.addOnGlobalLayoutListener(() -> scheduleRefresh(activity));
        vto.addOnScrollChangedListener(() -> scheduleRefresh(activity));
    }

    private static void scheduleRefresh(Activity activity) {
        if (refreshScheduled || activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        refreshScheduled = true;
        MAIN.postDelayed(() -> {
            refreshScheduled = false;
            refreshHud(activity);
        }, 60L);
    }

    public static void refreshHud(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            attachObserver(activity);
            applyBrightnessBoost(activity);

            View contentView = activity.findViewById(android.R.id.content);
            if (!(contentView instanceof ViewGroup)) return;
            ViewGroup content = (ViewGroup) contentView;

            FrameLayout hudRoot = ensureHudRoot(activity, content);
            ViewGroup preview = findPreviewView(activity);
            if (preview == null || !isPreviewVisiblyOnScreen(preview)) {
                hudRoot.setVisibility(View.GONE);
                return;
            }

            int[] contentLoc = new int[2];
            int[] pvLoc = new int[2];
            content.getLocationInWindow(contentLoc);
            preview.getLocationInWindow(pvLoc);
            int relLeft = pvLoc[0] - contentLoc[0];
            int relTop = pvLoc[1] - contentLoc[1];
            int pvW = preview.getWidth();
            int pvH = preview.getHeight();
            if (pvW <= 0 || pvH <= 0) {
                hudRoot.setVisibility(View.GONE);
                return;
            }

            ViewGroup.LayoutParams rawLp = hudRoot.getLayoutParams();
            if (rawLp instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) rawLp;
                if (flp.width != pvW || flp.height != pvH
                        || flp.leftMargin != relLeft || flp.topMargin != relTop) {
                    flp.width = pvW;
                    flp.height = pvH;
                    flp.leftMargin = relLeft;
                    flp.topMargin = relTop;
                    hudRoot.setLayoutParams(flp);
                }
            }
            if (hudRoot.getVisibility() != View.VISIBLE) {
                hudRoot.setVisibility(View.VISIBLE);
            }
            boolean pbActive = LocketPhotobooth.isSessionActive();
            boolean pbDeveloping = LocketPhotobooth.isDeveloping();
            if (!pbActive && content.getChildAt(content.getChildCount() - 1) != hudRoot) {
                hudRoot.bringToFront();
            }

            LocketPreviewWarp.applyLiveEffect(preview);
            ensureSurfaceTintFallback(hudRoot, preview);
            ensureGridOverlay(hudRoot);
            ensureTimerPill(activity, hudRoot, pbActive);
            ensureZoomPill(activity, hudRoot, pbActive, pbDeveloping, pvW);
            ensureHudControl(activity, hudRoot, pbActive);
            if (pbActive) {
                LocketPhotobooth.syncOverlayWithPreview(activity, preview);
            }
        });
    }

    static boolean isPreviewVisiblyOnScreen(ViewGroup preview) {
        if (!preview.isAttachedToWindow() || !preview.isShown()
                || preview.getWidth() <= 0 || preview.getHeight() <= 0) {
            return false;
        }
        Rect vis = new Rect();
        if (!preview.getGlobalVisibleRect(vis)) {
            return false;
        }
        return vis.width() >= preview.getWidth() / 3
            && vis.height() >= preview.getHeight() / 3;
    }

    private static FrameLayout ensureHudRoot(Activity activity, ViewGroup content) {
        View existing = findByTag(content, HUD_ROOT_TAG);
        if (existing instanceof FrameLayout) {
            return (FrameLayout) existing;
        }
        FrameLayout hudRoot = new FrameLayout(activity);
        hudRoot.setTag(HUD_ROOT_TAG);
        hudRoot.setClickable(false);
        hudRoot.setFocusable(false);
        hudRoot.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        content.addView(hudRoot, lp);
        lastTimerState = null;
        lastZoomState = null;
        lastHudState = null;
        return hudRoot;
    }

    static ViewGroup findPreviewView(Activity activity) {
        ViewGroup tracked = LocketPreviewWarp.getActivePreviewView();
        if (tracked != null && isPreviewVisiblyOnScreen(tracked)) return tracked;
        if (activity == null) return null;
        View root = activity.findViewById(android.R.id.content);
        if (!(root instanceof ViewGroup)) return null;
        ViewGroup scanned = scanForPreview((ViewGroup) root);
        return scanned != null ? scanned : tracked;
    }

    private static ViewGroup scanForPreview(ViewGroup group) {
        if (group.getTag() == HUD_ROOT_TAG) return null;
        String name = group.getClass().getName();
        if ((name.contains("PreviewView") || hasSurfaceProviderMethod(group))
                && group.getVisibility() == View.VISIBLE && group.getWidth() > 0) {
            return group;
        }
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof ViewGroup) {
                ViewGroup found = scanForPreview((ViewGroup) child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean hasSurfaceProviderMethod(ViewGroup group) {
        try {
            group.getClass().getMethod("getSurfaceProvider");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void applyBrightnessBoost(Activity activity) {
        if (activity.getWindow() == null) return;
        WindowManager.LayoutParams lp = activity.getWindow().getAttributes();
        float target = LocketSettings.isBrightnessBoostEnabled() ? 1.0f : -1.0f;
        if (Math.abs(lp.screenBrightness - target) > 0.01f) {
            lp.screenBrightness = target;
            activity.getWindow().setAttributes(lp);
        }
    }

    /**
     * When PreviewView uses SurfaceView (no TextureView child), RenderEffect cannot run
     * directly on the hardware Surface. Provide a subtle translucent tint preview without
     * ever blocking or blacking out the SurfaceView; full grading still runs on capture.
     */
    private static void ensureSurfaceTintFallback(FrameLayout hudRoot, ViewGroup preview) {
        View existing = findByTag(hudRoot, TINT_TAG);
        String activeId = LocketSettings.getFilmStyleId();
        boolean needTint = LocketSettings.cameraPatchRegistered()
            && !LocketFilmStyle.ORIGINAL_ID.equals(activeId)
            && LocketPreviewWarp.findTextureView(preview) == null;
        if (!needTint) {
            if (existing != null) existing.setVisibility(View.GONE);
            return;
        }
        if (existing == null) {
            existing = new View(hudRoot.getContext());
            existing.setTag(TINT_TAG);
            existing.setClickable(false);
            existing.setFocusable(false);
            hudRoot.addView(existing, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        LocketFilmStyle.Preset preset = LocketFilmStyle.presetFor(activeId);
        int[] rgb = LocketFilmStyle.applyToPixel(preset, 200, 180, 160, 50, 50, 100, 100);
        int alpha = preset.saturation <= 0.01 ? 0x36 : 0x24;
        existing.setBackgroundColor(Color.argb(alpha, rgb[0], rgb[1], rgb[2]));
        existing.setVisibility(View.VISIBLE);
    }

    private static void ensureGridOverlay(ViewGroup container) {
        View existing = findByTag(container, GRID_TAG);
        boolean show = LocketSettings.isGridOverlayEnabled();
        if (!show) {
            if (existing != null) existing.setVisibility(View.GONE);
            return;
        }
        if (existing == null) {
            GridView grid = new GridView(container.getContext());
            grid.setTag(GRID_TAG);
            grid.setClickable(false);
            grid.setFocusable(false);
            container.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            existing.setVisibility(View.VISIBLE);
        }
    }

    /**
     * Top-center Timer pill matching iOS Locket (⏱ / ⏱ 3s / ⏱ 5s / ⏱ 10s).
     */
    private static void ensureTimerPill(Activity activity, ViewGroup container, boolean pbActive) {
        View existing = findByTag(container, TIMER_TAG);
        if (pbActive || !LocketSettings.isCameraTimerEnabled()) {
            if (existing != null) container.removeView(existing);
            lastTimerState = null;
            return;
        }

        int sec = LocketSettings.getCameraTimerSec();
        boolean armed = sec > 0;
        String state = "center:" + sec;
        if (existing != null && state.equals(lastTimerState)) {
            return;
        }
        lastTimerState = state;
        if (existing != null) container.removeView(existing);

        TextView pill = new TextView(activity);
        pill.setTag(TIMER_TAG);
        pill.setText(armed ? ("⏱ " + sec + "s") : "⏱");
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setTextColor(armed ? 0xFF111113 : 0xFFF5F5F7);
        pill.setPadding(dp(activity, 11), dp(activity, 5), dp(activity, 11), dp(activity, 5));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(armed ? 0xEEFFB000 : 0x77141417);
        bg.setCornerRadius(dp(activity, 999));
        if (!armed) bg.setStroke(1, 0x33FFFFFF);
        pill.setBackground(bg);

        pill.setOnClickListener(v -> {
            int cur = LocketSettings.getCameraTimerSec();
            int next = cur <= 0 ? 3 : (cur == 3 ? 5 : (cur == 5 ? 10 : 0));
            LocketSettings.setInt(LocketSettings.KEY_CAMERA_TIMER_SEC, next);
            refreshHud(activity);
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.topMargin = dp(activity, 12);
        container.addView(pill, lp);
    }

    /**
     * Top-right Lens / Zoom switcher (0.5x / 1x / 2x / 3x / 5x) occupying the top-right corner.
     */
    private static void ensureZoomPill(
        Activity activity,
        ViewGroup container,
        boolean pbActive,
        boolean pbDeveloping,
        int previewWidth
    ) {
        View existing = findByTag(container, ZOOM_TAG);
        if (pbDeveloping || !LocketSettings.isZoomPickerEnabled()) {
            if (existing != null) container.removeView(existing);
            lastZoomState = null;
            return;
        }

        boolean compact = pbActive || previewWidth < dp(activity, 345);
        String state = pbActive + ":" + compact + ":" + Math.round(activeZoomRatio * 10f);
        if (existing != null && state.equals(lastZoomState)) {
            return;
        }
        lastZoomState = state;
        if (existing != null) container.removeView(existing);

        if (pbActive) {
            final float[] cycle = { 0.5f, 1.0f, 2.0f, 3.0f, 5.0f };
            TextView pill = new TextView(activity);
            pill.setTag(ZOOM_TAG);
            pill.setText(formatZoomLabel(activeZoomRatio, true));
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            pill.setTypeface(Typeface.DEFAULT_BOLD);
            pill.setTextColor(Math.abs(activeZoomRatio - 1.0f) > 0.05f ? 0xFF111113 : 0xFFF5F5F7);
            pill.setPadding(dp(activity, 10), dp(activity, 5), dp(activity, 10), dp(activity, 5));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Math.abs(activeZoomRatio - 1.0f) > 0.05f ? 0xEEFFB000 : 0x77141417);
            bg.setCornerRadius(dp(activity, 999));
            if (Math.abs(activeZoomRatio - 1.0f) <= 0.05f) bg.setStroke(1, 0x33FFFFFF);
            pill.setBackground(bg);
            pill.setOnClickListener(v -> {
                int idx = 1;
                for (int i = 0; i < cycle.length; i++) {
                    if (Math.abs(activeZoomRatio - cycle[i]) < 0.05f) {
                        idx = (i + 1) % cycle.length;
                        break;
                    }
                }
                applyZoomRatio(activity, cycle[idx]);
            });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.TOP | Gravity.END;
            lp.topMargin = dp(activity, 12);
            lp.rightMargin = dp(activity, 12);
            container.addView(pill, lp);
            return;
        }

        final float[] ratios = compact
            ? new float[]{ 0.5f, 1.0f, 2.0f, 5.0f }
            : new float[]{ 0.5f, 1.0f, 2.0f, 3.0f, 5.0f };

        LinearLayout bar = new LinearLayout(activity);
        bar.setTag(ZOOM_TAG);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(activity, 3), dp(activity, 3), dp(activity, 3), dp(activity, 3));
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(0x77141417);
        barBg.setCornerRadius(dp(activity, 999));
        barBg.setStroke(1, 0x33FFFFFF);
        bar.setBackground(barBg);

        int chipSize = dp(activity, 22);
        for (int i = 0; i < ratios.length; i++) {
            float ratio = ratios[i];
            boolean selected = Math.abs(activeZoomRatio - ratio) < 0.05f;
            TextView chip = new TextView(activity);
            chip.setText(formatZoomLabel(ratio, selected));
            chip.setGravity(Gravity.CENTER);
            chip.setIncludeFontPadding(false);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, selected ? 9.5f : 9f);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            chip.setTextColor(selected ? 0xFF111113 : 0xFFE4E4E7);

            GradientDrawable chipBg = new GradientDrawable();
            chipBg.setShape(GradientDrawable.OVAL);
            chipBg.setColor(selected ? 0xEEFFB000 : Color.TRANSPARENT);
            chip.setBackground(chipBg);

            chip.setOnClickListener(v -> applyZoomRatio(activity, ratio));

            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(chipSize, chipSize);
            if (i > 0) cLp.leftMargin = dp(activity, 2);
            bar.addView(chip, cLp);
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.topMargin = dp(activity, 12);
        lp.rightMargin = dp(activity, 12);
        container.addView(bar, lp);
    }

    private static String formatZoomLabel(float ratio, boolean withX) {
        String base = Math.abs(ratio - 0.5f) < 0.05f
            ? "0.5"
            : String.valueOf(Math.round(ratio));
        return withX ? (base + "×") : base;
    }

    public static void applyZoomRatio(Activity activity, float ratio) {
        activeZoomRatio = ratio;
        lastZoomState = null;
        refreshHud(activity);
        setZoomInternal(activity, ratio, true);
    }

    private static void setZoomInternal(Activity activity, float ratio, boolean allowUltrawideFallback) {
        boolean dispatched = false;
        ViewGroup preview = findPreviewView(activity);
        if (preview != null) {
            try {
                Method getController = preview.getClass().getMethod("getController");
                Object cameraController = getController.invoke(preview);
                if (cameraController != null) {
                    Method setZoom = cameraController.getClass().getMethod("setZoomRatio", float.class);
                    Object res = setZoom.invoke(cameraController, ratio);
                    watchZoomFuture(activity, res, ratio, allowUltrawideFallback);
                    dispatched = true;
                }
            } catch (Throwable ignored) {
            }
        }

        Object locketZoomCtrl = zoomControllerRef.get();
        if (locketZoomCtrl != null) {
            try {
                Method setZoom = locketZoomCtrl.getClass().getMethod("e", float.class);
                Object res = setZoom.invoke(locketZoomCtrl, ratio);
                watchZoomFuture(activity, res, ratio, allowUltrawideFallback);
                dispatched = true;
            } catch (Throwable ignored) {
            }
        }

        if (!dispatched && activity != null && !activity.isFinishing()) {
            Toast.makeText(activity, "Camera chưa sẵn sàng để đổi ống kính", Toast.LENGTH_SHORT).show();
        }
    }

    private static void watchZoomFuture(
        Activity activity,
        Object result,
        float requestedRatio,
        boolean allowUltrawideFallback
    ) {
        if (!(result instanceof Future<?>)) return;
        final Future<?> future = (Future<?>) result;
        MAIN.postDelayed(() -> {
            if (!future.isDone()) return;
            try {
                future.get();
            } catch (Throwable failure) {
                if (requestedRatio < 0.99f) {
                    if (allowUltrawideFallback && Math.abs(requestedRatio - 0.5f) < 0.05f) {
                        setZoomInternal(activity, 0.6f, false);
                    } else if (activity != null && !activity.isFinishing()) {
                        activeZoomRatio = 1.0f;
                        lastZoomState = null;
                        refreshHud(activity);
                        Toast.makeText(activity, "Camera hiện tại không hỗ trợ 0.5×", Toast.LENGTH_SHORT).show();
                    }
                }
            }
        }, 160L);
    }

    static void showCountdownView(Activity activity, int secondsLeft, Runnable onCancel) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        View contentView = activity.findViewById(android.R.id.content);
        if (!(contentView instanceof ViewGroup)) return;
        FrameLayout hudRoot = ensureHudRoot(activity, (ViewGroup) contentView);
        if (hudRoot.getVisibility() != View.VISIBLE) return;

        View existing = findByTag(hudRoot, COUNTDOWN_TAG);
        LinearLayout box;
        TextView numberTv;
        if (existing instanceof LinearLayout && ((LinearLayout) existing).getChildCount() >= 2) {
            box = (LinearLayout) existing;
            numberTv = (TextView) box.getChildAt(0);
        } else {
            if (existing != null) hudRoot.removeView(existing);
            box = new LinearLayout(activity);
            box.setTag(COUNTDOWN_TAG);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER);

            numberTv = new TextView(activity);
            numberTv.setTextColor(0xFFFFFFFF);
            numberTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 68f);
            numberTv.setTypeface(Typeface.DEFAULT_BOLD);
            numberTv.setGravity(Gravity.CENTER);
            numberTv.setShadowLayer(12f, 0f, 3f, 0xBB000000);
            box.addView(numberTv);

            TextView cancelPill = new TextView(activity);
            cancelPill.setText("✕ Hủy hẹn giờ");
            cancelPill.setTextColor(0xFFF5F5F7);
            cancelPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            cancelPill.setTypeface(Typeface.DEFAULT_BOLD);
            cancelPill.setPadding(dp(activity, 14), dp(activity, 6), dp(activity, 14), dp(activity, 6));
            GradientDrawable cBg = new GradientDrawable();
            cBg.setColor(0xBB141417);
            cBg.setCornerRadius(dp(activity, 999));
            cBg.setStroke(1, 0x44FFFFFF);
            cancelPill.setBackground(cBg);
            cancelPill.setOnClickListener(v -> {
                if (onCancel != null) onCancel.run();
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.topMargin = dp(activity, 6);
            box.addView(cancelPill, cLp);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER;
            hudRoot.addView(box, lp);
        }

        numberTv.setText(String.valueOf(secondsLeft));
        numberTv.setScaleX(1.22f);
        numberTv.setScaleY(1.22f);
        numberTv.setAlpha(0.75f);
        numberTv.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(240L).start();
        box.bringToFront();
    }

    static void hideCountdownView(Activity activity) {
        if (activity == null) return;
        View contentView = activity.findViewById(android.R.id.content);
        if (!(contentView instanceof ViewGroup)) return;
        View hudRoot = findByTag((ViewGroup) contentView, HUD_ROOT_TAG);
        if (!(hudRoot instanceof ViewGroup)) return;
        View existing = findByTag((ViewGroup) hudRoot, COUNTDOWN_TAG);
        if (existing != null) {
            ((ViewGroup) hudRoot).removeView(existing);
        }
    }

    /**
     * Bottom-right collapsed floating button OR expanded iOS-style inline camera carousel.
     */
    private static void ensureHudControl(Activity activity, ViewGroup container, boolean pbActive) {
        boolean cameraEnabled = LocketSettings.cameraPatchRegistered();
        boolean photoboothEnabled = LocketSettings.photoboothPatchRegistered();
        View existing = findByTag(container, HUD_TAG);
        if (pbActive || (!cameraEnabled && !photoboothEnabled)) {
            if (existing != null) existing.setVisibility(View.GONE);
            lastHudState = null;
            return;
        }

        String activeStyle = LocketSettings.getFilmStyleId();
        int pbCount = photoboothEnabled ? LocketSettings.getPhotoboothCount() : 0;
        String state = cameraEnabled + ":" + photoboothEnabled + ":" + carouselExpanded
            + ":" + activeStyle + ":" + pbCount;
        if (existing != null && state.equals(lastHudState)) {
            return;
        }
        lastHudState = state;
        if (existing != null) {
            container.removeView(existing);
        }

        if (!carouselExpanded) {
            boolean filterActive = cameraEnabled
                && !LocketFilmStyle.ORIGINAL_ID.equals(activeStyle);
            boolean anyActive = filterActive || pbCount > 0;

            TextView fab = new TextView(activity);
            fab.setTag(HUD_TAG);
            fab.setText("✨");
            fab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            fab.setGravity(Gravity.CENTER);
            fab.setTextColor(anyActive ? 0xFF111113 : 0xFFF5F5F7);
            GradientDrawable fabBg = new GradientDrawable();
            fabBg.setShape(GradientDrawable.OVAL);
            fabBg.setColor(anyActive ? 0xEEFFB000 : 0xB3141417);
            fabBg.setStroke(dp(activity, 1), anyActive ? 0xFFFFFFFF : 0x44FFFFFF);
            fab.setBackground(fabBg);
            fab.setElevation(dp(activity, 4));

            fab.setOnClickListener(v -> {
                carouselExpanded = true;
                refreshHud(activity);
            });
            fab.setOnLongClickListener(v -> {
                showFilterAndPhotoboothSheet(activity);
                return true;
            });

            int size = dp(activity, 40);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
            lp.gravity = Gravity.BOTTOM | Gravity.END;
            lp.rightMargin = dp(activity, 12);
            lp.bottomMargin = dp(activity, 12);
            container.addView(fab, lp);
            return;
        }

        // Expanded iOS-style inline camera carousel: [ ✕ ]  [ cam1 cam2 cam3 ... ]  [ 🎞 ]
        LinearLayout bar = new LinearLayout(activity);
        bar.setTag(HUD_TAG);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(activity, 10), dp(activity, 6), dp(activity, 10), dp(activity, 6));
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(0x88111114);
        barBg.setCornerRadius(dp(activity, 22));
        barBg.setStroke(1, 0x2AFFFFFF);
        bar.setBackground(barBg);

        // Left close button (✕)
        TextView closeBtn = circleIconBtn(activity, "✕", false);
        closeBtn.setOnClickListener(v -> {
            carouselExpanded = false;
            refreshHud(activity);
        });
        bar.addView(closeBtn, new LinearLayout.LayoutParams(dp(activity, 34), dp(activity, 34)));

        // Center horizontal retro camera carousel
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout items = new LinearLayout(activity);
        items.setOrientation(LinearLayout.HORIZONTAL);
        items.setGravity(Gravity.CENTER_VERTICAL);

        LocketFilmStyle.Preset[] presets = LocketFilmStyle.presets();
        for (int i = 0; i < presets.length; i++) {
            LocketFilmStyle.Preset preset = presets[i];
            boolean selected = preset.id.equals(activeStyle);
            int bodyColor = CAMERA_BODY_COLORS[i % CAMERA_BODY_COLORS.length];

            LinearLayout cell = new LinearLayout(activity);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(dp(activity, 6), dp(activity, 2), dp(activity, 6), dp(activity, 2));

            MiniCameraView cam = new MiniCameraView(activity, bodyColor, selected);
            int camW = dp(activity, selected ? 44 : 38);
            int camH = dp(activity, selected ? 32 : 28);
            cell.addView(cam, new LinearLayout.LayoutParams(camW, camH));

            TextView lbl = new TextView(activity);
            lbl.setText(shortName(preset.label));
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            lbl.setTextColor(selected ? 0xFFFFB000 : 0xDDE4E4E7);
            if (selected) lbl.setTypeface(Typeface.DEFAULT_BOLD);
            lbl.setSingleLine(true);
            cell.addView(lbl);

            cell.setOnClickListener(v -> {
                LocketSettings.setFilmStyleId(preset.id);
                refreshHud(activity);
            });
            items.addView(cell);
        }
        scroll.addView(items);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sLp.leftMargin = dp(activity, 6);
        sLp.rightMargin = dp(activity, 6);
        bar.addView(scroll, sLp);

        // Right Photobooth & Filter Sheet button
        TextView sheetBtn = circleIconBtn(activity, "🎞", true);
        sheetBtn.setOnClickListener(v -> showFilterAndPhotoboothSheet(activity));
        bar.addView(sheetBtn, new LinearLayout.LayoutParams(dp(activity, 34), dp(activity, 34)));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM;
        lp.leftMargin = dp(activity, 10);
        lp.rightMargin = dp(activity, 10);
        lp.bottomMargin = dp(activity, 10);
        container.addView(bar, lp);
    }

    /**
     * Dark Bottom Sheet drawer ("Kho Filter & Photobooth") matching the iOS reference UI.
     */
    public static void showFilterAndPhotoboothSheet(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF5141417);
        float r = dp(activity, 26);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        root.setBackground(bg);
        root.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 18));

        // Drag handle
        View handle = new View(activity);
        GradientDrawable hBg = new GradientDrawable();
        hBg.setColor(0x55FFFFFF);
        hBg.setCornerRadius(dp(activity, 99));
        handle.setBackground(hBg);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 4));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = dp(activity, 12);
        root.addView(handle, hLp);

        // Header row: Title + Aqua Settings shortcut
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(activity);
        title.setText("Kho Filter & Photobooth ♡");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        title.setTextColor(0xFFF5F5F7);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView aquaBtn = new TextView(activity);
        aquaBtn.setText("⚙ Aqua");
        aquaBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        aquaBtn.setTypeface(Typeface.DEFAULT_BOLD);
        aquaBtn.setTextColor(0xFFFFB000);
        aquaBtn.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        GradientDrawable aBg = new GradientDrawable();
        aBg.setColor(0x22FFB000);
        aBg.setCornerRadius(dp(activity, 999));
        aBg.setStroke(1, 0x55FFB000);
        aquaBtn.setBackground(aBg);
        aquaBtn.setOnClickListener(v -> {
            dialog.dismiss();
            LocketSettingsPage.show(activity);
        });
        header.addView(aquaBtn);
        root.addView(header);

        ScrollView vertical = new ScrollView(activity);
        vertical.setVerticalScrollBarEnabled(false);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(activity, 12), 0, dp(activity, 8));

        // Section 1: Film & Lens Filters horizontal strip
        if (LocketSettings.cameraPatchRegistered()) {
            content.addView(sectionHeader(activity, "✨ Filter màu & ống kính"));
            HorizontalScrollView fScroll = new HorizontalScrollView(activity);
            fScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout fRow = new LinearLayout(activity);
            fRow.setOrientation(LinearLayout.HORIZONTAL);

            String activeStyle = LocketSettings.getFilmStyleId();
            for (LocketFilmStyle.Preset preset : LocketFilmStyle.presets()) {
                boolean selected = preset.id.equals(activeStyle);
                LinearLayout card = new LinearLayout(activity);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setGravity(Gravity.CENTER_HORIZONTAL);
                card.setPadding(dp(activity, 4), dp(activity, 4), dp(activity, 4), dp(activity, 4));

                View tile = new View(activity);
                int[] rgb = LocketFilmStyle.applyToPixel(preset, 210, 165, 130, 50, 50, 100, 100);
                GradientDrawable tileBg = new GradientDrawable();
                tileBg.setColor(Color.rgb(rgb[0], rgb[1], rgb[2]));
                tileBg.setCornerRadius(dp(activity, 14));
                tileBg.setStroke(dp(activity, selected ? 2 : 1), selected ? 0xFFFFB000 : 0x33FFFFFF);
                tile.setBackground(tileBg);
                card.addView(tile, new LinearLayout.LayoutParams(dp(activity, 64), dp(activity, 64)));

                TextView name = new TextView(activity);
                name.setText(preset.label);
                name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                name.setTextColor(selected ? 0xFFFFB000 : 0xFFE4E4E7);
                name.setGravity(Gravity.CENTER);
                name.setMaxLines(2);
                name.setPadding(0, dp(activity, 4), 0, 0);
                card.addView(name, new LinearLayout.LayoutParams(dp(activity, 70), ViewGroup.LayoutParams.WRAP_CONTENT));

                card.setOnClickListener(v -> {
                    LocketSettings.setFilmStyleId(preset.id);
                    dialog.dismiss();
                    refreshHud(activity);
                });
                fRow.addView(card);
            }
            fScroll.addView(fRow);
            content.addView(fScroll);
        }

        // Sections 2..5: Photobooth 2, 3, 4, 6 Ảnh
        if (LocketSettings.photoboothPatchRegistered()) {
            int activeCount = LocketSettings.getPhotoboothCount();
            String activeTheme = LocketSettings.getPhotoboothFrameColor();
            int[] counts = {2, 3, 4, 6};

            for (int shotCount : counts) {
                content.addView(sectionHeader(activity, "📸 Photobooth " + shotCount + " Ảnh"));
                HorizontalScrollView pbScroll = new HorizontalScrollView(activity);
                pbScroll.setHorizontalScrollBarEnabled(false);
                LinearLayout pbRow = new LinearLayout(activity);
                pbRow.setOrientation(LinearLayout.HORIZONTAL);

                for (LocketPhotobooth.FrameTheme theme : LocketPhotobooth.FRAME_THEMES) {
                    boolean selected = (activeCount == shotCount && theme.id.equals(activeTheme));
                    LinearLayout card = new LinearLayout(activity);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setGravity(Gravity.CENTER_HORIZONTAL);
                    card.setPadding(dp(activity, 4), dp(activity, 4), dp(activity, 4), dp(activity, 4));

                    View thumb = LocketPhotobooth.createFrameThumbView(activity, shotCount, theme, selected);
                    card.addView(thumb, new LinearLayout.LayoutParams(dp(activity, 68), dp(activity, 84)));

                    TextView lbl = new TextView(activity);
                    lbl.setText(theme.label);
                    lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                    lbl.setTextColor(selected ? 0xFFFFB000 : 0xFFE4E4E7);
                    lbl.setGravity(Gravity.CENTER);
                    lbl.setMaxLines(2);
                    lbl.setPadding(0, dp(activity, 4), 0, 0);
                    card.addView(lbl, new LinearLayout.LayoutParams(dp(activity, 72), ViewGroup.LayoutParams.WRAP_CONTENT));

                    card.setOnClickListener(v -> {
                        LocketSettings.setPhotoboothCount(shotCount);
                        LocketSettings.setString(LocketSettings.KEY_PHOTOBOOTH_FRAME_COLOR, theme.id);
                        dialog.dismiss();
                        refreshHud(activity);
                        LocketPhotobooth.startCaptureSession(activity, shotCount);
                    });
                    pbRow.addView(card);
                }
                pbScroll.addView(pbRow);
                content.addView(pbScroll);
            }
        }

        vertical.addView(content);
        int sheetHeight = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.56f);
        root.addView(vertical, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, sheetHeight));

        dialog.setContentView(root);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawableResource(android.R.color.transparent);
            win.setGravity(Gravity.BOTTOM);
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            win.setDimAmount(0.35f);
        }
        dialog.show();
    }

    private static TextView sectionHeader(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(0xFFF5F5F7);
        tv.setPadding(dp(ctx, 4), dp(ctx, 12), dp(ctx, 4), dp(ctx, 6));
        return tv;
    }

    private static TextView circleIconBtn(Context ctx, String icon, boolean goldAccent) {
        TextView tv = new TextView(ctx);
        tv.setText(icon);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(goldAccent ? 0xFF111113 : 0xFFF5F5F7);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(goldAccent ? 0xEEFFB000 : 0x55FFFFFF);
        tv.setBackground(bg);
        return tv;
    }

    private static String shortName(String full) {
        if (full == null) return "";
        int sp = full.indexOf(' ');
        if (full.length() <= 9 || sp < 0) return full;
        return full.substring(0, sp);
    }

    private static View findByTag(ViewGroup parent, Object tag) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View c = parent.getChildAt(i);
            if (c.getTag() == tag) return c;
        }
        return null;
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    /**
     * Retro mini-camera icon drawn on Canvas for the viewfinder filter carousel.
     */
    private static final class MiniCameraView extends View {
        private final int bodyColor;
        private final boolean selected;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        MiniCameraView(Context ctx, int bodyColor, boolean selected) {
            super(ctx);
            this.bodyColor = bodyColor;
            this.selected = selected;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float pad = 3f;

            // Top shutter bump
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(bodyColor);
            canvas.drawRoundRect(new RectF(w * 0.22f, pad, w * 0.44f, h * 0.26f), 4f, 4f, paint);

            // Camera body
            RectF body = new RectF(pad, h * 0.18f, w - pad, h - pad);
            canvas.drawRoundRect(body, h * 0.22f, h * 0.22f, paint);

            // Center lens ring
            float cx = w * 0.52f;
            float cy = h * 0.56f;
            float r = Math.min(w, h) * 0.26f;
            paint.setColor(0xFF18181B);
            canvas.drawCircle(cx, cy, r, paint);
            paint.setColor(0xFF3F3F46);
            canvas.drawCircle(cx, cy, r * 0.62f, paint);
            paint.setColor(0xAAFFFFFF);
            canvas.drawCircle(cx - r * 0.22f, cy - r * 0.22f, r * 0.18f, paint);

            // Small flash window
            paint.setColor(0xDDFFFFFF);
            canvas.drawRoundRect(new RectF(w * 0.74f, h * 0.26f, w * 0.88f, h * 0.38f), 2f, 2f, paint);

            // Selection ring
            if (selected) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(3.5f);
                paint.setColor(0xFFFFB000);
                canvas.drawRoundRect(body, h * 0.22f, h * 0.22f, paint);
            }
        }
    }

    private static final class GridView extends View {
        private final Paint paint = new Paint();

        GridView(Context ctx) {
            super(ctx);
            paint.setColor(0x55FFFFFF);
            paint.setStrokeWidth(2f);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            canvas.drawLine(w / 3f, 0f, w / 3f, h, paint);
            canvas.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, paint);
            canvas.drawLine(0f, h / 3f, w, h / 3f, paint);
            canvas.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, paint);
        }
    }
}
