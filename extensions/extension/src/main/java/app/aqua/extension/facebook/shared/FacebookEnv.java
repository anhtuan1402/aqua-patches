package app.aqua.extension.facebook.shared;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
import android.os.Build;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Locale;

/** Runtime helpers for accessing Facebook's application context, active activity, locale, and theme. */
@SuppressWarnings("unused")
public final class FacebookEnv {
    private static volatile Context appContext;
    private static volatile WeakReference<Activity> topActivityRef = new WeakReference<>(null);
    private static volatile WeakReference<Activity> mainTabActivityRef = new WeakReference<>(null);

    private FacebookEnv() { }

    public static void init(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (app != null) {
            appContext = app;
        }
        Activity activity = activityOf(context);
        if (activity != null) {
            topActivityRef = new WeakReference<>(activity);
            if (activity.getClass().getName().endsWith("FbMainTabActivity")) {
                mainTabActivityRef = new WeakReference<>(activity);
            }
        }
    }

    public static void onActivityDestroy(Activity activity) {
        if (activity == null) return;
        if (topActivityRef.get() == activity) {
            topActivityRef = new WeakReference<>(null);
        }
        if (mainTabActivityRef.get() == activity) {
            mainTabActivityRef = new WeakReference<>(null);
        }
    }

    public static Context appContext() {
        Context cached = appContext;
        if (cached != null) return cached;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method currentApp = at.getMethod("currentApplication");
            Object result = currentApp.invoke(null);
            if (result instanceof Application) {
                appContext = ((Application) result).getApplicationContext();
                return appContext;
            }
        } catch (Throwable ignored) {
            // Fall through.
        }
        return null;
    }

    public static Activity currentActivity() {
        Activity activity = topActivityRef.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return null;
        }
        return activity;
    }

    public static Activity mainTabActivity() {
        Activity activity = mainTabActivityRef.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return null;
        }
        return activity;
    }

    public static Activity activityOf(Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) return (Activity) current;
            current = ((ContextWrapper) current).getBaseContext();
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    public static boolean isVietnamese(Context context) {
        Locale locale = null;
        if (context != null) {
            Configuration config = context.getResources().getConfiguration();
            if (config != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    locale = config.getLocales().get(0);
                } else {
                    locale = config.locale;
                }
            }
        }
        if (locale == null) locale = Locale.getDefault();
        return locale != null && "vi".equalsIgnoreCase(locale.getLanguage());
    }

    public static boolean isDarkMode(Context context) {
        if (context == null) return false;
        int mode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }
}
