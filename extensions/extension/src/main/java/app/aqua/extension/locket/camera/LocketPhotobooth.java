package app.aqua.extension.locket.camera;

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

import app.aqua.extension.locket.settings.LocketSettings;

/**
 * iOS-style Photobooth on Locket's camera viewfinder.
 * Supports 2, 3, 4, or 6 sequential shots, 8 decorative frame themes,
 * Canvas-drawn mini thumbnails, and a blurred "ĐANG RỬA ẢNH" developing animation.
 */
@SuppressWarnings("unused")
public final class LocketPhotobooth {

    public static final class FrameTheme {
        public final String id;
        public final String label;
        public final int bgColor;
        public final int accentColor;
        public final int textColor;
        public final String footerTag;

        FrameTheme(String id, String label, int bgColor, int accentColor, int textColor, String footerTag) {
            this.id = id;
            this.label = label;
            this.bgColor = bgColor;
            this.accentColor = accentColor;
            this.textColor = textColor;
            this.footerTag = footerTag;
        }
    }

    public static final FrameTheme[] FRAME_THEMES = {
        new FrameTheme("dark", "Đen Classic", 0xFF141416, 0xFF2E2E34, 0xFFE4E4E7, "LOCKET"),
        new FrameTheme("white", "Trắng Polaroid", 0xFFF7F7F5, 0xFFD4D4D8, 0xFF18181B, "LOCKET"),
        new FrameTheme("film35", "Cuộn Film 35mm", 0xFF0E0E10, 0xFFFF9F1C, 0xFFFFB74D, "KODAK 400"),
        new FrameTheme("noel", "Noel Đỏ", 0xFF7F101E, 0xFFF4C430, 0xFFFFF5E1, "MERRY XMAS"),
        new FrameTheme("winter", "Mùa Đông", 0xFF1B2B44, 0xFFA5D8FF, 0xFFEAF6FF, "WINTER"),
        new FrameTheme("birthday", "Sinh Nhật", 0xFFFFF3E0, 0xFFFF6B8B, 0xFF5D2E46, "HAPPY BDAY"),
        new FrameTheme("pastel", "Pastel Pink", 0xFFFADCE8, 0xFFE87EA1, 0xFF5A243B, "SWEET"),
        new FrameTheme("gold", "Locket Gold", 0xFF261C05, 0xFFFFD166, 0xFFFFD166, "LOCKET GOLD"),
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Session activeSession;
    private static boolean shutterTouchActive;
    private static Rect lastShutterRect;
    private static int countdownToken;
    private static volatile boolean countdownActive;
    private static boolean bypassTouchIntercept;

    private static final class Session {
        final WeakReference<Activity> activityRef;
        final int shotCount;
        final FrameLayout overlay;
        final View flashView;
        final TextView counterBadge;
        final TextView cancelBtn;
        final List<Bitmap> frames = new ArrayList<>();
        boolean developing;
        boolean ended;

        Session(
            Activity activity,
            int shotCount,
            FrameLayout overlay,
            View flashView,
            TextView counterBadge,
            TextView cancelBtn
        ) {
            this.activityRef = new WeakReference<>(activity);
            this.shotCount = shotCount;
            this.overlay = overlay;
            this.flashView = flashView;
            this.counterBadge = counterBadge;
            this.cancelBtn = cancelBtn;
        }
    }

    private LocketPhotobooth() { }

    public static FrameTheme themeFor(String id) {
        if (id != null) {
            for (FrameTheme t : FRAME_THEMES) {
                if (t.id.equals(id)) return t;
            }
        }
        return FRAME_THEMES[0];
    }

    /**
     * Visual thumbnail view rendering the exact mini photobooth layout & decorative frame.
     */
    public static View createFrameThumbView(Context ctx, int shotCount, FrameTheme theme, boolean selected) {
        return new FrameThumbView(ctx, shotCount, theme, selected);
    }

    public static void showConfigSheet(Activity activity, Runnable onChanged) {
        if (activity == null || activity.isFinishing()) return;
        LocketCameraHud.showFilterAndPhotoboothSheet(activity);
    }

    public static boolean isSessionActive() {
        Session s = activeSession;
        return s != null && !s.ended;
    }

    public static boolean isDeveloping() {
        Session s = activeSession;
        return s != null && !s.ended && s.developing;
    }

    public static boolean isCapturing() {
        Session s = activeSession;
        return s != null && !s.ended && !s.developing;
    }

    public static void installWindowHook(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        Window window = activity.getWindow();
        if (window == null) return;
        Window.Callback current = window.getCallback();
        if (current == null) return;
        if (Proxy.isProxyClass(current.getClass())
                && Proxy.getInvocationHandler(current) instanceof WindowCallbackHandler) {
            return;
        }
        Window.Callback wrapped = (Window.Callback) Proxy.newProxyInstance(
            Window.Callback.class.getClassLoader(),
            new Class<?>[]{ Window.Callback.class },
            new WindowCallbackHandler(activity, current)
        );
        window.setCallback(wrapped);
    }

    public static void startCaptureSession(Activity activity, int shotCount) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || shotCount <= 0) {
            return;
        }
        Session existing = activeSession;
        if (existing != null && !existing.ended) {
            if (existing.developing) return;
            cancelSession(activity);
        }

        ViewGroup previewView = LocketCameraHud.findPreviewView(activity);
        if (previewView == null) {
            Toast.makeText(activity, "Hãy mở màn hình Camera để chụp Photobooth", Toast.LENGTH_SHORT).show();
            return;
        }

        installWindowHook(activity);

        FrameLayout overlay = new FrameLayout(activity);
        overlay.setClickable(false);
        overlay.setFocusable(false);

        View flashView = new View(activity);
        flashView.setBackgroundColor(Color.WHITE);
        flashView.setAlpha(0f);
        overlay.addView(flashView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top pill: [ 📸 0 / 4 • Bấm nút chụp ]  [ ✕ ]
        LinearLayout topPill = new LinearLayout(activity);
        topPill.setOrientation(LinearLayout.HORIZONTAL);
        topPill.setGravity(Gravity.CENTER_VERTICAL);
        topPill.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 6), dp(activity, 6));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0xBB141417);
        pillBg.setCornerRadius(dp(activity, 999));
        pillBg.setStroke(1, 0x44FFFFFF);
        topPill.setBackground(pillBg);

        TextView counterBadge = new TextView(activity);
        counterBadge.setText("📸 0 / " + shotCount + " • Bấm nút chụp");
        counterBadge.setTextColor(0xFFF5F5F7);
        counterBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        counterBadge.setTypeface(Typeface.DEFAULT_BOLD);
        topPill.addView(counterBadge);

        TextView cancelBtn = new TextView(activity);
        cancelBtn.setText("✕");
        cancelBtn.setGravity(Gravity.CENTER);
        cancelBtn.setTextColor(0xFFF5F5F7);
        cancelBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        cancelBtn.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable xBg = new GradientDrawable();
        xBg.setShape(GradientDrawable.OVAL);
        xBg.setColor(0x33FFFFFF);
        cancelBtn.setBackground(xBg);
        LinearLayout.LayoutParams xLp = new LinearLayout.LayoutParams(dp(activity, 24), dp(activity, 24));
        xLp.leftMargin = dp(activity, 10);
        topPill.addView(cancelBtn, xLp);

        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        pillLp.topMargin = dp(activity, 12);
        overlay.addView(topPill, pillLp);

        Session session = new Session(activity, shotCount, overlay, flashView, counterBadge, cancelBtn);
        activeSession = session;
        shutterTouchActive = false;
        lastShutterRect = null;

        cancelBtn.setOnClickListener(v -> cancelSession(activity));

        syncOverlayWithPreview(activity, previewView);
        LocketCameraHud.collapseCarousel();
        LocketCameraHud.refreshHud(activity);
    }

    public static void cancelSession(Activity activity) {
        cancelCountdown(activity);
        Session s = activeSession;
        activeSession = null;
        shutterTouchActive = false;
        lastShutterRect = null;
        if (s != null) {
            s.ended = true;
            if (s.overlay.getParent() instanceof ViewGroup) {
                ((ViewGroup) s.overlay.getParent()).removeView(s.overlay);
            }
            for (Bitmap b : s.frames) {
                if (b != null && !b.isRecycled()) b.recycle();
            }
            s.frames.clear();
        }
        if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
            LocketCameraHud.refreshHud(activity);
        }
    }

    public static void syncOverlayWithPreview(Activity activity, ViewGroup previewView) {
        Session s = activeSession;
        if (s == null || s.ended || activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        if (previewView == null) {
            previewView = LocketCameraHud.findPreviewView(activity);
        }
        if (previewView == null || !previewView.isAttachedToWindow()
                || previewView.getWidth() <= 0 || previewView.getHeight() <= 0) {
            return;
        }
        View contentView = activity.findViewById(android.R.id.content);
        ViewGroup hostContainer = (contentView instanceof ViewGroup)
            ? (ViewGroup) contentView : previewView;

        if (s.overlay.getParent() != hostContainer) {
            if (s.overlay.getParent() instanceof ViewGroup) {
                ((ViewGroup) s.overlay.getParent()).removeView(s.overlay);
            }
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                previewView.getWidth(), previewView.getHeight());
            if (hostContainer != previewView) {
                int[] hostLoc = new int[2];
                int[] pvLoc = new int[2];
                hostContainer.getLocationInWindow(hostLoc);
                previewView.getLocationInWindow(pvLoc);
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.leftMargin = pvLoc[0] - hostLoc[0];
                lp.topMargin = pvLoc[1] - hostLoc[1];
            }
            hostContainer.addView(s.overlay, lp);
        } else if (hostContainer != previewView
                && s.overlay.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) s.overlay.getLayoutParams();
            int[] hostLoc = new int[2];
            int[] pvLoc = new int[2];
            hostContainer.getLocationInWindow(hostLoc);
            previewView.getLocationInWindow(pvLoc);
            int relLeft = pvLoc[0] - hostLoc[0];
            int relTop = pvLoc[1] - hostLoc[1];
            int pvW = previewView.getWidth();
            int pvH = previewView.getHeight();
            if (flp.width != pvW || flp.height != pvH
                    || flp.leftMargin != relLeft || flp.topMargin != relTop) {
                flp.gravity = Gravity.TOP | Gravity.START;
                flp.width = pvW;
                flp.height = pvH;
                flp.leftMargin = relLeft;
                flp.topMargin = relTop;
                s.overlay.setLayoutParams(flp);
            }
        }
        if (s.overlay.getVisibility() != View.VISIBLE) {
            s.overlay.setVisibility(View.VISIBLE);
        }
        if (hostContainer.getChildAt(hostContainer.getChildCount() - 1) != s.overlay) {
            s.overlay.bringToFront();
        }
    }

    public static void triggerShot(Activity activity) {
        Session s = activeSession;
        if (s == null || s.ended || s.developing || activity == null
                || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        ViewGroup previewView = LocketCameraHud.findPreviewView(activity);
        if (previewView == null || !previewView.isAttachedToWindow()) {
            Toast.makeText(activity, "Camera đang chuyển, thử lại nhé", Toast.LENGTH_SHORT).show();
            return;
        }
        syncOverlayWithPreview(activity, previewView);

        Bitmap frame = grabPreviewBitmap(previewView);
        if (frame == null || frame.isRecycled() || frame.getWidth() <= 0 || frame.getHeight() <= 0) {
            Toast.makeText(activity, "Camera đang chuyển, thử lại nhé", Toast.LENGTH_SHORT).show();
            return;
        }

        s.overlay.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        s.flashView.setAlpha(0.85f);
        s.flashView.animate().alpha(0f).setDuration(200L).start();

        s.frames.add(frame);
        int taken = s.frames.size();
        s.counterBadge.setText("📸 " + taken + " / " + s.shotCount + " • Bấm nút chụp");

        if (taken >= s.shotCount) {
            s.developing = true;
            s.cancelBtn.setVisibility(View.GONE);
            showDevelopingOverlay(activity, s);
        }
    }

    private static boolean handleDispatchTouchEvent(Activity activity, MotionEvent ev) {
        if (bypassTouchIntercept || activity == null || ev == null) {
            return false;
        }

        Session s = activeSession;
        boolean pbActive = s != null && !s.ended && s.activityRef.get() == activity;
        boolean timerArmed = LocketSettings.isCameraTimerEnabled() && LocketSettings.getCameraTimerSec() > 0;

        if (!pbActive && !timerArmed && !countdownActive) {
            shutterTouchActive = false;
            return false;
        }

        int action = ev.getActionMasked();
        int rawX = Math.round(ev.getRawX());
        int rawY = Math.round(ev.getRawY());

        if (action == MotionEvent.ACTION_DOWN && pbActive && !s.developing
                && isInsideViewOnScreen(s.cancelBtn, rawX, rawY, dp(activity, 12))) {
            shutterTouchActive = false;
            return false;
        }

        ViewGroup preview = LocketCameraHud.findPreviewView(activity);

        if (pbActive && s.developing) {
            if (action == MotionEvent.ACTION_DOWN) {
                Rect shutter = (preview != null && LocketCameraHud.isPreviewVisiblyOnScreen(preview))
                    ? findShutterButtonRect(activity, preview) : lastShutterRect;
                if (shutter != null && shutter.contains(rawX, rawY)) {
                    shutterTouchActive = true;
                    return true;
                }
                return false;
            }
            if (shutterTouchActive) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    shutterTouchActive = false;
                }
                return true;
            }
            return false;
        }

        if (action == MotionEvent.ACTION_DOWN) {
            if (preview == null || !LocketCameraHud.isPreviewVisiblyOnScreen(preview)) {
                shutterTouchActive = false;
                return false;
            }
            Rect shutter = findShutterButtonRect(activity, preview);
            if (shutter != null && shutter.contains(rawX, rawY)) {
                shutterTouchActive = true;
                lastShutterRect = shutter;
                return true;
            }
            shutterTouchActive = false;
            return false;
        }

        if (shutterTouchActive) {
            if (action == MotionEvent.ACTION_UP) {
                shutterTouchActive = false;
                Rect hit = lastShutterRect != null ? new Rect(lastShutterRect) : null;
                if (hit != null) {
                    int slop = dp(activity, 20);
                    hit.inset(-slop, -slop);
                    if (hit.contains(rawX, rawY)) {
                        if (countdownActive) {
                            cancelCountdown(activity);
                        } else if (timerArmed) {
                            int sec = LocketSettings.getCameraTimerSec();
                            Rect shotRect = new Rect(lastShutterRect);
                            startCountdown(activity, sec, () -> {
                                if (isSessionActive()) {
                                    triggerShot(activity);
                                } else {
                                    dispatchNativeShutterTap(activity, shotRect);
                                }
                            });
                        } else if (pbActive) {
                            triggerShot(activity);
                        }
                    }
                }
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                shutterTouchActive = false;
                return true;
            }
            return true;
        }
        return false;
    }

    private static void cancelCountdown(Activity activity) {
        countdownToken++;
        countdownActive = false;
        LocketCameraHud.hideCountdownView(activity);
    }

    private static void startCountdown(Activity activity, int totalSeconds, Runnable onComplete) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || totalSeconds <= 0) {
            if (onComplete != null) onComplete.run();
            return;
        }
        final int token = ++countdownToken;
        countdownActive = true;
        tickCountdown(activity, token, totalSeconds, onComplete);
    }

    private static void tickCountdown(
        Activity activity,
        int token,
        int remaining,
        Runnable onComplete
    ) {
        if (token != countdownToken || !countdownActive
                || activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        ViewGroup preview = LocketCameraHud.findPreviewView(activity);
        if (preview == null || !LocketCameraHud.isPreviewVisiblyOnScreen(preview)) {
            cancelCountdown(activity);
            return;
        }
        if (remaining <= 0) {
            countdownActive = false;
            LocketCameraHud.hideCountdownView(activity);
            if (onComplete != null) onComplete.run();
            return;
        }
        LocketCameraHud.showCountdownView(activity, remaining, () -> cancelCountdown(activity));
        if (!LocketSettings.isHapticsDisabled()) {
            preview.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        MAIN.postDelayed(() -> tickCountdown(activity, token, remaining - 1, onComplete), 1000L);
    }

    private static void dispatchNativeShutterTap(Activity activity, Rect screenRect) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || screenRect == null) {
            return;
        }
        Window window = activity.getWindow();
        if (window == null || window.getCallback() == null) return;
        View decor = window.getDecorView();
        int[] decorLoc = new int[2];
        decor.getLocationOnScreen(decorLoc);
        final float x = screenRect.centerX() - decorLoc[0];
        final float y = screenRect.centerY() - decorLoc[1];
        final long downTime = SystemClock.uptimeMillis();

        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        bypassTouchIntercept = true;
        try {
            window.getCallback().dispatchTouchEvent(down);
        } finally {
            bypassTouchIntercept = false;
            down.recycle();
        }

        MAIN.postDelayed(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            Window w = activity.getWindow();
            if (w == null || w.getCallback() == null) return;
            MotionEvent up = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0);
            up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            bypassTouchIntercept = true;
            try {
                w.getCallback().dispatchTouchEvent(up);
            } finally {
                bypassTouchIntercept = false;
                up.recycle();
            }
        }, 45L);
    }

    private static boolean isInsideViewOnScreen(View view, int rawX, int rawY, int slopPx) {
        if (view == null || view.getVisibility() != View.VISIBLE
                || !view.isAttachedToWindow() || view.getWidth() <= 0 || view.getHeight() <= 0) {
            return false;
        }
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        return rawX >= loc[0] - slopPx && rawX <= loc[0] + view.getWidth() + slopPx
            && rawY >= loc[1] - slopPx && rawY <= loc[1] + view.getHeight() + slopPx;
    }

    private static Rect findShutterButtonRect(Activity activity, ViewGroup preview) {
        if (activity == null || preview == null || !preview.isAttachedToWindow()
                || preview.getWidth() <= 0 || preview.getHeight() <= 0) {
            return null;
        }
        View contentView = activity.findViewById(android.R.id.content);
        if (!(contentView instanceof ViewGroup)) return null;

        int[] pvLoc = new int[2];
        preview.getLocationOnScreen(pvLoc);
        Rect pvRect = new Rect(pvLoc[0], pvLoc[1],
            pvLoc[0] + preview.getWidth(), pvLoc[1] + preview.getHeight());

        int[] cLoc = new int[2];
        contentView.getLocationOnScreen(cLoc);
        Rect contentRect = new Rect(cLoc[0], cLoc[1],
            cLoc[0] + contentView.getWidth(), cLoc[1] + contentView.getHeight());

        Rect accessible = findShutterViaAccessibility((ViewGroup) contentView, pvRect, contentRect, activity);
        if (accessible != null) {
            int pad = dp(activity, 6);
            accessible.inset(-pad, -pad);
            return accessible;
        }

        int safeBottom = contentRect.bottom;
        if (Build.VERSION.SDK_INT >= 23) {
            WindowInsets insets = contentView.getRootWindowInsets();
            if (insets != null) {
                int bottomInset = Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                    : insets.getSystemWindowInsetBottom();
                View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
                if (decor != null) {
                    int[] dLoc = new int[2];
                    decor.getLocationOnScreen(dLoc);
                    int decorBottom = dLoc[1] + decor.getHeight();
                    if (contentRect.bottom >= decorBottom - dp(activity, 4)) {
                        safeBottom = Math.max(pvRect.bottom, contentRect.bottom - bottomInset);
                    }
                }
            }
        }

        int spaceBelow = safeBottom - pvRect.bottom;
        if (spaceBelow < dp(activity, 60)) return null;

        int cx = pvRect.centerX();
        int halfW = Math.min(dp(activity, 52), Math.max(dp(activity, 40), pvRect.width() / 7));
        int historyReserve = Math.min(dp(activity, 64), Math.max(dp(activity, 36), spaceBelow / 5));
        int controlsH = Math.max(dp(activity, 80), spaceBelow - historyReserve);
        int cy = pvRect.bottom + Math.round(controlsH * 0.46f);
        int halfH = Math.max(dp(activity, 54), Math.round(controlsH * 0.34f));
        int top = Math.max(pvRect.bottom + dp(activity, 12), cy - halfH);
        int bottom = Math.min(safeBottom - dp(activity, 32), cy + halfH);
        if (bottom <= top) return null;

        return new Rect(cx - halfW, top, cx + halfW, bottom);
    }

    @SuppressWarnings("deprecation")
    private static Rect findShutterViaAccessibility(
        ViewGroup root,
        Rect pvRect,
        Rect contentRect,
        Activity activity
    ) {
        if (Build.VERSION.SDK_INT < 18) return null;
        int minSize = dp(activity, 44);
        int maxSize = dp(activity, 136);
        int maxSquish = dp(activity, 26);
        int maxCenterOffset = dp(activity, 44);
        int pvCenterX = pvRect.centerX();

        Rect bestRect = null;
        int bestArea = 0;

        Deque<View> viewQueue = new ArrayDeque<>();
        viewQueue.add(root);
        int visitedViews = 0;

        while (!viewQueue.isEmpty() && visitedViews < 120) {
            View v = viewQueue.poll();
            if (v == null || !v.isShown()) continue;
            visitedViews++;

            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    viewQueue.add(vg.getChildAt(i));
                }
            }

            try {
                AccessibilityNodeProvider provider = v.getAccessibilityNodeProvider();
                if (provider == null) continue;
                AccessibilityNodeInfo host = provider.createAccessibilityNodeInfo(-1);
                if (host == null) continue;

                Deque<AccessibilityNodeInfo> nodeQueue = new ArrayDeque<>();
                nodeQueue.add(host);
                int visitedNodes = 0;
                Rect r = new Rect();

                while (!nodeQueue.isEmpty() && visitedNodes < 320) {
                    AccessibilityNodeInfo node = nodeQueue.poll();
                    if (node == null) continue;
                    visitedNodes++;
                    try {
                        if (node.isVisibleToUser() && node.isClickable()) {
                            node.getBoundsInScreen(r);
                            int w = r.width();
                            int h = r.height();
                            if (w >= minSize && w <= maxSize && h >= minSize && h <= maxSize
                                    && Math.abs(w - h) <= maxSquish
                                    && r.top >= pvRect.bottom - dp(activity, 16)
                                    && r.bottom <= contentRect.bottom
                                    && Math.abs(r.centerX() - pvCenterX) <= maxCenterOffset) {
                                int area = w * h;
                                if (area > bestArea) {
                                    bestArea = area;
                                    bestRect = new Rect(r);
                                }
                            }
                        }
                        int childCount = node.getChildCount();
                        for (int i = 0; i < childCount && visitedNodes + nodeQueue.size() < 320; i++) {
                            AccessibilityNodeInfo child = node.getChild(i);
                            if (child != null) nodeQueue.add(child);
                        }
                    } finally {
                        node.recycle();
                    }
                }
                while (!nodeQueue.isEmpty()) {
                    AccessibilityNodeInfo rem = nodeQueue.poll();
                    if (rem != null) rem.recycle();
                }
            } catch (Throwable ignored) {
            }
        }
        return bestRect;
    }

    private static final class WindowCallbackHandler implements InvocationHandler {
        private final WeakReference<Activity> activityRef;
        private final Window.Callback delegate;

        WindowCallbackHandler(Activity activity, Window.Callback delegate) {
            this.activityRef = new WeakReference<>(activity);
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("equals".equals(name) && args != null && args.length == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name) && (args == null || args.length == 0)) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(name) && (args == null || args.length == 0)) {
                return "AquaWindowCallback(" + delegate + ")";
            }
            if ("dispatchTouchEvent".equals(name) && args != null && args.length == 1
                    && args[0] instanceof MotionEvent) {
                Activity act = activityRef.get();
                if (act != null && handleDispatchTouchEvent(act, (MotionEvent) args[0])) {
                    return Boolean.TRUE;
                }
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                Throwable target = e.getTargetException();
                if (target != null) throw target;
                throw e;
            }
        }
    }

    private static void showDevelopingOverlay(Activity activity, Session s) {
        List<Bitmap> rawFrames = new ArrayList<>(s.frames);
        s.frames.clear();
        if (rawFrames.isEmpty()) {
            cancelSession(activity);
            Toast.makeText(activity, "Không chụp được khung hình nào", Toast.LENGTH_SHORT).show();
            return;
        }

        s.overlay.removeAllViews();

        // Blurred developing backdrop from first frame
        Bitmap first = rawFrames.get(0);
        Bitmap tiny = Bitmap.createScaledBitmap(first, 20, 20, true);
        Bitmap blurred = Bitmap.createScaledBitmap(tiny, 360, 360, true);
        if (tiny != first && !tiny.isRecycled()) tiny.recycle();

        ImageView blurBg = new ImageView(activity);
        blurBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        blurBg.setImageBitmap(blurred);
        blurBg.setAlpha(0.95f);
        s.overlay.addView(blurBg, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View scrim = new View(activity);
        scrim.setBackgroundColor(0x33000000);
        s.overlay.addView(scrim, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView pill = new TextView(activity);
        pill.setText("✨ ĐANG RỬA ẢNH");
        pill.setTextColor(0xFFF5F5F7);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setPadding(dp(activity, 16), dp(activity, 8), dp(activity, 16), dp(activity, 8));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0xAA242428);
        pillBg.setCornerRadius(dp(activity, 999));
        pillBg.setStroke(1, 0x44FFFFFF);
        pill.setBackground(pillBg);

        FrameLayout.LayoutParams pLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        pLp.bottomMargin = dp(activity, 24);
        s.overlay.addView(pill, pLp);

        new Thread(() -> {
            long startMs = System.currentTimeMillis();
            List<Bitmap> graded = new ArrayList<>(rawFrames.size());
            for (Bitmap raw : rawFrames) {
                if (raw == null || raw.isRecycled() || raw.getWidth() <= 0 || raw.getHeight() <= 0) {
                    continue;
                }
                // TextureView.getBitmap() and PixelCopy read pre-RenderEffect frames,
                // so always apply the active FilmStyle recipe when developing.
                Bitmap g = LocketFilmStyle.applyCurrent(raw);
                if (g != null && !g.isRecycled()) {
                    graded.add(g);
                }
                if (g != raw && !raw.isRecycled()) raw.recycle();
            }
            Bitmap composed = graded.isEmpty() ? null : composePhotobooth(graded);
            long elapsed = System.currentTimeMillis() - startMs;
            long remaining = Math.max(0L, 650L - elapsed);
            MAIN.postDelayed(() -> {
                s.ended = true;
                if (activeSession == s) activeSession = null;
                shutterTouchActive = false;
                lastShutterRect = null;
                if (s.overlay.getParent() instanceof ViewGroup) {
                    ((ViewGroup) s.overlay.getParent()).removeView(s.overlay);
                }
                if (blurred != null && !blurred.isRecycled()) blurred.recycle();
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    LocketCameraHud.refreshHud(activity);
                    if (composed != null) {
                        showResultDialog(activity, graded, composed);
                        return;
                    }
                    Toast.makeText(activity, "Không xử lý được ảnh Photobooth", Toast.LENGTH_SHORT).show();
                }
                for (Bitmap b : graded) if (b != null && !b.isRecycled()) b.recycle();
                if (composed != null && !composed.isRecycled()) composed.recycle();
            }, remaining);
        }, "AquaPhotoboothDevelop").start();
    }

    private static Bitmap grabPreviewBitmap(ViewGroup previewView) {
        if (previewView == null || !previewView.isAttachedToWindow()) return null;
        try {
            TextureView tv = findTextureView(previewView);
            if (tv != null && tv.isAttachedToWindow() && tv.isAvailable()
                    && tv.getWidth() > 0 && tv.getHeight() > 0) {
                Bitmap bmp = tv.getBitmap();
                if (bmp != null && !bmp.isRecycled() && bmp.getWidth() > 0 && bmp.getHeight() > 0) {
                    return bmp;
                }
            }
        } catch (Throwable ignored) {
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                SurfaceView sv = findSurfaceView(previewView);
                if (sv != null && sv.isAttachedToWindow()
                        && sv.getWidth() > 0 && sv.getHeight() > 0) {
                    SurfaceHolder holder = sv.getHolder();
                    Surface surface = holder != null ? holder.getSurface() : null;
                    if (surface != null && surface.isValid()) {
                        Bitmap copy = grabSurfaceViewBitmap(sv);
                        if (copy != null) return copy;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            Object res = previewView.getClass().getMethod("getBitmap").invoke(previewView);
            if (res instanceof Bitmap) {
                Bitmap bmp = (Bitmap) res;
                if (!bmp.isRecycled() && bmp.getWidth() > 0 && bmp.getHeight() > 0) return bmp;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Bitmap grabSurfaceViewBitmap(SurfaceView sv) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null;
        int w = sv.getWidth();
        int h = sv.getHeight();
        if (w <= 0 || h <= 0 || !sv.isAttachedToWindow()) return null;
        final Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final int[] resultCode = { -1 };
        HandlerThread ht = new HandlerThread("AquaPixelCopy");
        ht.start();
        boolean completed = false;
        try {
            PixelCopy.request(sv, bmp, copyResult -> {
                resultCode[0] = copyResult;
                latch.countDown();
            }, new Handler(ht.getLooper()));
            completed = latch.await(500L, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        } finally {
            ht.quitSafely();
        }
        if (completed && resultCode[0] == PixelCopy.SUCCESS) {
            return bmp;
        }
        if (completed && !bmp.isRecycled()) {
            bmp.recycle();
        }
        return null;
    }

    private static SurfaceView findSurfaceView(ViewGroup root) {
        for (int i = root.getChildCount() - 1; i >= 0; i--) {
            View child = root.getChildAt(i);
            if (child instanceof SurfaceView && child.getVisibility() == View.VISIBLE) {
                return (SurfaceView) child;
            } else if (child instanceof ViewGroup) {
                SurfaceView nested = findSurfaceView((ViewGroup) child);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static TextureView findTextureView(ViewGroup root) {
        TextureView fallback = null;
        for (int i = root.getChildCount() - 1; i >= 0; i--) {
            View child = root.getChildAt(i);
            if (child instanceof TextureView && child.getVisibility() == View.VISIBLE) {
                TextureView tv = (TextureView) child;
                if (tv.isAvailable()) return tv;
                fallback = tv;
            } else if (child instanceof ViewGroup) {
                TextureView nested = findTextureView((ViewGroup) child);
                if (nested != null) {
                    if (nested.isAvailable()) return nested;
                    if (fallback == null) fallback = nested;
                }
            }
        }
        return fallback;
    }

    static Bitmap composePhotobooth(List<Bitmap> frames) {
        if (frames == null || frames.isEmpty()) return null;
        int count = frames.size();
        int layoutMode = LocketSettings.getPhotoboothLayout(); // 0=auto, 1=strip, 2=grid
        boolean useGrid = layoutMode == 2 || (layoutMode == 0 && (count == 4 || count == 6));

        int cols = useGrid ? 2 : 1;
        int rows = (int) Math.ceil(count / (double) cols);

        FrameTheme theme = themeFor(LocketSettings.getPhotoboothFrameColor());
        boolean isFilm35 = "film35".equals(theme.id);

        int cellW = 540;
        int cellH = 540;
        int sidePad = isFilm35 ? 68 : 34;
        int topPad = 34;
        int gap = 20;
        int footerH = 84;

        int outW = sidePad * 2 + cols * cellW + (cols - 1) * gap;
        int outH = topPad * 2 + rows * cellH + (rows - 1) * gap + footerH;

        Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(theme.bgColor);

        // Decorative border & theme ornaments
        drawFrameDecorations(canvas, outW, outH, theme);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(4f);
        borderPaint.setColor(theme.accentColor);

        for (int i = 0; i < count; i++) {
            int r = i / cols;
            int c = i % cols;
            int left = sidePad + c * (cellW + gap);
            int top = topPad + r * (cellH + gap);
            Bitmap src = frames.get(i);
            if (src == null || src.isRecycled() || src.getWidth() <= 0 || src.getHeight() <= 0) {
                continue;
            }
            int minSide = Math.min(src.getWidth(), src.getHeight());
            int sx = (src.getWidth() - minSide) / 2;
            int sy = (src.getHeight() - minSide) / 2;
            Rect srcRect = new Rect(sx, sy, sx + minSide, sy + minSide);
            RectF dstRect = new RectF(left, top, left + cellW, top + cellH);
            canvas.drawBitmap(src, srcRect, dstRect, p);
            canvas.drawRect(dstRect, borderPaint);
        }

        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(theme.textColor);
        tp.setTextSize(28f);
        tp.setTypeface(Typeface.DEFAULT_BOLD);
        tp.setTextAlign(Paint.Align.CENTER);
        String date = new SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(new Date());
        canvas.drawText(date + "  •  " + theme.footerTag, outW / 2f, outH - 34f, tp);

        return out;
    }

    private static void drawFrameDecorations(Canvas canvas, int w, int h, FrameTheme theme) {
        Paint deco = new Paint(Paint.ANTI_ALIAS_FLAG);
        if ("film35".equals(theme.id)) {
            // 35mm sprocket holes on left & right edges
            deco.setColor(0xFFEDEDED);
            int holeW = 24;
            int holeH = 34;
            for (int y = 26; y < h - 30; y += 64) {
                canvas.drawRoundRect(new RectF(18, y, 18 + holeW, y + holeH), 6, 6, deco);
                canvas.drawRoundRect(new RectF(w - 18 - holeW, y, w - 18, y + holeH), 6, 6, deco);
            }
        } else if ("noel".equals(theme.id) || "winter".equals(theme.id)) {
            // Snow dots around the border
            deco.setColor(0xCCFFFFFF);
            int[] xs = {22, w - 24, w / 4, w * 3 / 4, 30, w - 30, w / 2};
            int[] ys = {18, 22, h - 18, h - 22, h / 2, h / 3, h - 72};
            for (int i = 0; i < xs.length; i++) {
                canvas.drawCircle(xs[i], ys[i], 5f + (i % 3) * 2f, deco);
            }
            deco.setStyle(Paint.Style.STROKE);
            deco.setStrokeWidth(6f);
            deco.setColor(theme.accentColor);
            canvas.drawRoundRect(new RectF(12, 12, w - 12, h - 12), 18, 18, deco);
        } else if ("birthday".equals(theme.id) || "pastel".equals(theme.id)) {
            int[] colors = {0xFFFF6B8B, 0xFFFFC75F, 0xFF845EC2, 0xFF4D96FF, 0xFF6BCB77};
            for (int i = 0; i < 16; i++) {
                deco.setColor(colors[i % colors.length]);
                float cx = (i % 2 == 0) ? 16f : (w - 16f);
                float cy = 32f + (i * (h - 64f) / 16f);
                canvas.drawCircle(cx, cy, 7f, deco);
            }
        } else if ("gold".equals(theme.id)) {
            deco.setStyle(Paint.Style.STROKE);
            deco.setStrokeWidth(6f);
            deco.setColor(theme.accentColor);
            canvas.drawRoundRect(new RectF(12, 12, w - 12, h - 12), 18, 18, deco);
        }
    }

    private static void showResultDialog(Activity activity, List<Bitmap> shots, Bitmap initialComposed) {
        Dialog dialog = new Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        final Bitmap[] currentRef = {initialComposed};

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0B0B0D);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(activity, 18), dp(activity, 28), dp(activity, 18), dp(activity, 24));

        // Top bar: title + Strip/Grid layout toggle
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(activity);
        title.setText("Photobooth • " + shots.size() + " ảnh");
        title.setTextColor(0xFFF5F5F7);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView layoutToggle = chipButton(activity,
            LocketSettings.getPhotoboothLayout() == 1 ? "Bố cục: Dải dọc" : "Bố cục: Lưới", false);
        topBar.addView(layoutToggle);
        root.addView(topBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Main preview image
        ImageView preview = new ImageView(activity);
        preview.setImageBitmap(currentRef[0]);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        pLp.topMargin = dp(activity, 14);
        pLp.bottomMargin = dp(activity, 14);
        root.addView(preview, pLp);

        // Live Frame Switcher strip (change frame without retaking!)
        android.widget.HorizontalScrollView frameScroll = new android.widget.HorizontalScrollView(activity);
        frameScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout frameRow = new LinearLayout(activity);
        frameRow.setOrientation(LinearLayout.HORIZONTAL);

        Runnable recompose = () -> {
            Bitmap next = composePhotobooth(shots);
            Bitmap old = currentRef[0];
            currentRef[0] = next;
            preview.setImageBitmap(next);
            if (old != null && !old.isRecycled()) old.recycle();
        };

        layoutToggle.setOnClickListener(v -> {
            int nextMode = LocketSettings.getPhotoboothLayout() == 1 ? 2 : 1;
            LocketSettings.setInt(LocketSettings.KEY_PHOTOBOOTH_LAYOUT, nextMode);
            layoutToggle.setText(nextMode == 1 ? "Bố cục: Dải dọc" : "Bố cục: Lưới");
            recompose.run();
        });

        for (FrameTheme theme : FRAME_THEMES) {
            TextView pill = chipButton(activity, theme.label,
                theme.id.equals(LocketSettings.getPhotoboothFrameColor()));
            pill.setOnClickListener(v -> {
                LocketSettings.setString(LocketSettings.KEY_PHOTOBOOTH_FRAME_COLOR, theme.id);
                recompose.run();
            });
            LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fp.rightMargin = dp(activity, 8);
            frameRow.addView(pill, fp);
        }
        frameScroll.addView(frameRow);
        LinearLayout.LayoutParams fsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fsLp.bottomMargin = dp(activity, 18);
        root.addView(frameScroll, fsLp);

        // Locket iOS-style bottom bar: [ ✕ ]   [ ➤ ]   [ ⬇ ]
        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER);

        TextView closeBtn = roundActionBtn(activity, "✕", 0xFF27272C, 0xFFF5F5F7, 52);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        actions.addView(closeBtn);

        TextView sendBtn = roundActionBtn(activity, "➤", 0xFFFFB000, 0xFF111113, 68);
        sendBtn.setOnClickListener(v -> {
            Uri uri = saveToGallery(activity, currentRef[0]);
            if (uri != null) {
                Intent share = new Intent(Intent.ACTION_SEND);
                share.setType("image/jpeg");
                share.putExtra(Intent.EXTRA_STREAM, uri);
                share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                activity.startActivity(Intent.createChooser(share, "Gửi ảnh Photobooth"));
            }
        });
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(dp(activity, 68), dp(activity, 68));
        sendLp.leftMargin = dp(activity, 34);
        sendLp.rightMargin = dp(activity, 34);
        actions.addView(sendBtn, sendLp);

        TextView saveBtn = roundActionBtn(activity, "⬇", 0xFF27272C, 0xFFF5F5F7, 52);
        saveBtn.setOnClickListener(v -> {
            Uri uri = saveToGallery(activity, currentRef[0]);
            Toast.makeText(activity,
                uri != null ? "Đã lưu vào Thư viện (Pictures/Locket)!" : "Lỗi lưu ảnh",
                Toast.LENGTH_SHORT).show();
        });
        actions.addView(saveBtn);

        root.addView(actions);
        dialog.setContentView(root);
        dialog.setOnDismissListener(d -> {
            for (Bitmap b : shots) if (!b.isRecycled()) b.recycle();
            if (currentRef[0] != null && !currentRef[0].isRecycled()) currentRef[0].recycle();
        });
        dialog.show();
    }

    private static TextView roundActionBtn(Context ctx, String icon, int bgColor, int fgColor, int sizeDp) {
        TextView tv = new TextView(ctx);
        tv.setText(icon);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(fgColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeDp > 60 ? 24f : 18f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(bgColor);
        tv.setBackground(bg);
        int px = dp(ctx, sizeDp);
        tv.setLayoutParams(new LinearLayout.LayoutParams(px, px));
        return tv;
    }

    private static Uri saveToGallery(Context ctx, Bitmap bitmap) {
        String name = "Locket_Photobooth_" + System.currentTimeMillis() + ".jpg";
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Locket");
                Uri uri = ctx.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (OutputStream out = ctx.getContentResolver().openOutputStream(uri)) {
                        if (out != null) bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out);
                    }
                }
                return uri;
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES), "Locket");
                if (!dir.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                }
                File file = new File(dir, name);
                try (OutputStream out = new FileOutputStream(file)) {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out);
                }
                return Uri.fromFile(file);
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static TextView chipButton(Context ctx, String text, boolean active) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(active ? 0xFF111113 : 0xFFF5F5F7);
        tv.setPadding(dp(ctx, 10), dp(ctx, 10), dp(ctx, 10), dp(ctx, 10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(active ? 0xFFFFB000 : 0xFF27272C);
        bg.setCornerRadius(dp(ctx, 14));
        tv.setBackground(bg);
        return tv;
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    /**
     * Canvas-drawn visual mini-frame thumbnail for the Photobooth Bottom Sheet.
     */
    private static final class FrameThumbView extends View {
        private final int shotCount;
        private final FrameTheme theme;
        private final boolean selected;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        FrameThumbView(Context ctx, int shotCount, FrameTheme theme, boolean selected) {
            super(ctx);
            this.shotCount = shotCount;
            this.theme = theme;
            this.selected = selected;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float r = w * 0.14f;

            // Card background
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(theme.bgColor);
            canvas.drawRoundRect(new RectF(2, 2, w - 2, h - 2), r, r, paint);

            // Mini photo slots
            boolean grid = (shotCount == 4 || shotCount == 6);
            int cols = grid ? 2 : 1;
            int rows = (int) Math.ceil(shotCount / (double) cols);
            float padX = "film35".equals(theme.id) ? w * 0.18f : w * 0.13f;
            float padTop = h * 0.11f;
            float footer = h * 0.18f;
            float gap = w * 0.06f;

            float availW = w - padX * 2f - gap * (cols - 1);
            float availH = h - padTop - footer - gap * (rows - 1);
            float cellW = availW / cols;
            float cellH = availH / rows;

            paint.setColor(0x44FFFFFF);
            for (int i = 0; i < shotCount; i++) {
                int rr = i / cols;
                int cc = i % cols;
                float lx = padX + cc * (cellW + gap);
                float ty = padTop + rr * (cellH + gap);
                canvas.drawRoundRect(new RectF(lx, ty, lx + cellW, ty + cellH), 4f, 4f, paint);
            }

            // Sprocket holes for film35
            if ("film35".equals(theme.id)) {
                paint.setColor(0xCCFFFFFF);
                for (float y = h * 0.12f; y < h * 0.85f; y += h * 0.15f) {
                    canvas.drawRect(w * 0.05f, y, w * 0.12f, y + h * 0.08f, paint);
                    canvas.drawRect(w * 0.88f, y, w * 0.95f, y + h * 0.08f, paint);
                }
            }

            // Accent border or gold selected ring
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(selected ? 5f : 2.5f);
            paint.setColor(selected ? 0xFFFFB000 : theme.accentColor);
            canvas.drawRoundRect(new RectF(3, 3, w - 3, h - 3), r, r, paint);
        }
    }
}
