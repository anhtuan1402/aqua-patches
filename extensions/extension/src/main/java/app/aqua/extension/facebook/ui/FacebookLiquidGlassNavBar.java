package app.aqua.extension.facebook.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;

import java.lang.ref.WeakReference;

import app.aqua.extension.facebook.settings.FacebookPrefs;
import app.aqua.extension.facebook.shared.FacebookEnv;
import app.aqua.extension.facebook.shared.FacebookUi;

/**
 * Transforms Facebook's TabBarContainerLayout into a floating translucent Liquid Glass capsule
 * with specular edge refraction, crystalline sheen, and smooth selected-tab highlight.
 * Supports live toggling in Aqua Settings.
 */
@SuppressWarnings("unused")
public final class FacebookLiquidGlassNavBar {
    private static final String TAG = "AquaFbGlass";
    private static final int ORIGINAL_BG_TAG = 0x7A0B0001;
    private static final int ORIGINAL_MARGINS_TAG = 0x7A0B0002;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile WeakReference<ViewGroup> lastTabBarRef = new WeakReference<>(null);

    private FacebookLiquidGlassNavBar() { }

    /** Hooked at the end of TabBarContainerLayout.onLayout(...). */
    public static void onTabBarLayout(ViewGroup tabBar) {
        if (tabBar == null) return;
        lastTabBarRef = new WeakReference<>(tabBar);
        applyOrRestore(tabBar);
    }

    /** Hooked in FbMainTabActivityDelegate.onResume(). */
    public static void onActivityResume(Activity activity) {
        if (activity == null) return;
        MAIN.postDelayed(() -> refresh(activity), 220L);
    }

    /** Called live when the user toggles Liquid Glass in Aqua Settings. */
    public static void refresh(Activity activity) {
        ViewGroup cached = lastTabBarRef.get();
        if (cached != null && cached.isAttachedToWindow()) {
            MAIN.post(() -> applyOrRestore(cached));
            return;
        }
        Activity target = activity != null ? activity : FacebookEnv.mainTabActivity();
        if (target == null) target = FacebookEnv.currentActivity();
        if (target == null || target.isFinishing() || target.isDestroyed()) return;
        View decor = target.getWindow() != null ? target.getWindow().getDecorView() : null;
        if (decor instanceof ViewGroup) {
            ViewGroup found = findTabBar((ViewGroup) decor, 0);
            if (found != null) {
                lastTabBarRef = new WeakReference<>(found);
                MAIN.post(() -> applyOrRestore(found));
            }
        }
    }

    private static ViewGroup findTabBar(ViewGroup group, int depth) {
        if (depth > 14) return null;
        if (group.getClass().getName().endsWith("TabBarContainerLayout")) {
            return group;
        }
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof ViewGroup) {
                ViewGroup hit = findTabBar((ViewGroup) child, depth + 1);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private static void applyOrRestore(ViewGroup tabBar) {
        try {
            Context ctx = tabBar.getContext();
            boolean enabled = FacebookPrefs.bool(
                ctx,
                FacebookPrefs.LIQUID_GLASS_NAV,
                FacebookPrefs.DEFAULT_LIQUID_GLASS_NAV
            );
            boolean dark = FacebookEnv.isDarkMode(ctx);

            if (!enabled) {
                restoreOriginal(tabBar);
                return;
            }

            if (tabBar.getTag(ORIGINAL_BG_TAG) == null) {
                tabBar.setTag(ORIGINAL_BG_TAG, tabBar.getBackground() != null ? tabBar.getBackground() : Boolean.FALSE);
            }

            int hMargin = FacebookUi.dp(ctx, 12);
            int vMargin = FacebookUi.dp(ctx, 6);
            ViewGroup.LayoutParams lp = tabBar.getLayoutParams();
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                if (tabBar.getTag(ORIGINAL_MARGINS_TAG) == null) {
                    tabBar.setTag(ORIGINAL_MARGINS_TAG, new int[]{
                        mlp.leftMargin, mlp.topMargin, mlp.rightMargin, mlp.bottomMargin
                    });
                }
                if (mlp.leftMargin != hMargin || mlp.rightMargin != hMargin) {
                    mlp.leftMargin = hMargin;
                    mlp.rightMargin = hMargin;
                    mlp.topMargin = Math.max(mlp.topMargin, vMargin);
                    mlp.bottomMargin = Math.max(mlp.bottomMargin, vMargin);
                    tabBar.setLayoutParams(mlp);
                }
            }

            Drawable currentBg = tabBar.getBackground();
            if (!(currentBg instanceof LiquidGlassCapsuleDrawable)
                || ((LiquidGlassCapsuleDrawable) currentBg).darkMode != dark) {
                float radius = FacebookUi.dpF(ctx, 26f);
                tabBar.setBackground(new LiquidGlassCapsuleDrawable(ctx, dark, radius));
                tabBar.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
                    }
                });
                tabBar.setClipToOutline(true);
                tabBar.setElevation(FacebookUi.dpF(ctx, 12f));
            }

            if (tabBar.getParent() instanceof ViewGroup) {
                ViewGroup parent = (ViewGroup) tabBar.getParent();
                parent.setClipChildren(false);
                parent.setClipToPadding(false);
            }
            tabBar.invalidate();
        } catch (Throwable failure) {
            Log.d(TAG, "Liquid glass styling skipped", failure);
        }
    }

    private static void restoreOriginal(ViewGroup tabBar) {
        Object origBg = tabBar.getTag(ORIGINAL_BG_TAG);
        if (origBg != null) {
            tabBar.setBackground(origBg instanceof Drawable ? (Drawable) origBg : null);
            tabBar.setTag(ORIGINAL_BG_TAG, null);
        }
        Object origMargins = tabBar.getTag(ORIGINAL_MARGINS_TAG);
        if (origMargins instanceof int[] && tabBar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            int[] m = (int[]) origMargins;
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) tabBar.getLayoutParams();
            mlp.setMargins(m[0], m[1], m[2], m[3]);
            tabBar.setLayoutParams(mlp);
            tabBar.setTag(ORIGINAL_MARGINS_TAG, null);
        }
        tabBar.setClipToOutline(false);
        tabBar.setElevation(0f);
        tabBar.invalidate();
    }

    private static final class LiquidGlassCapsuleDrawable extends Drawable {
        final boolean darkMode;
        private final float radius;
        private final float strokeWidth;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF boundsF = new RectF();
        private final RectF borderF = new RectF();

        LiquidGlassCapsuleDrawable(Context ctx, boolean darkMode, float radius) {
            this.darkMode = darkMode;
            this.radius = radius;
            this.strokeWidth = Math.max(1.5f, FacebookUi.dpF(ctx, 1.15f));
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(strokeWidth);
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            boundsF.set(bounds);
            float inset = strokeWidth * 0.5f;
            borderF.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset);

            float h = Math.max(1f, boundsF.height());
            float w = Math.max(1f, boundsF.width());

            if (darkMode) {
                fillPaint.setShader(new LinearGradient(
                    0f, 0f, 0f, h,
                    new int[]{0xC8252A36, 0xB8181C24, 0xCC12151C},
                    new float[]{0f, 0.52f, 1f},
                    Shader.TileMode.CLAMP
                ));
                sheenPaint.setShader(new LinearGradient(
                    0f, 0f, w, h * 0.65f,
                    new int[]{0x3878B6FF, 0x18FFFFFF, 0x284599FF},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP
                ));
                borderPaint.setShader(new LinearGradient(
                    0f, 0f, 0f, h,
                    new int[]{0x66B8DCFF, 0x26FFFFFF, 0x443D7AE0},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP
                ));
            } else {
                fillPaint.setShader(new LinearGradient(
                    0f, 0f, 0f, h,
                    new int[]{0xD9FFFFFF, 0xC4F1F6FF, 0xD2E6F0FF},
                    new float[]{0f, 0.55f, 1f},
                    Shader.TileMode.CLAMP
                ));
                sheenPaint.setShader(new LinearGradient(
                    0f, 0f, w, h * 0.65f,
                    new int[]{0x55FFFFFF, 0x260866FF, 0x44FFFFFF},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP
                ));
                borderPaint.setShader(new LinearGradient(
                    0f, 0f, 0f, h,
                    new int[]{0xCCFFFFFF, 0x440866FF, 0x88B8D4FF},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP
                ));
            }
        }

        @Override
        public void draw(Canvas canvas) {
            if (boundsF.isEmpty()) return;
            canvas.drawRoundRect(boundsF, radius, radius, fillPaint);
            canvas.drawRoundRect(boundsF, radius, radius, sheenPaint);
            canvas.drawRoundRect(borderF, radius, radius, borderPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            sheenPaint.setAlpha(alpha);
            borderPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
