/*
 * Derived from zeldrisho/morphe-patches and Nezumi-2711/morphe-patches (GPL-3.0).
 */

package app.aqua.extension.zalo.backup;

import android.app.Activity;
import android.app.AlertDialog;
import android.accounts.AccountManager;
import android.accounts.AuthenticatorDescription;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import app.aqua.extension.zalo.shared.Browser;
import app.aqua.extension.zalo.shared.ZaloEnv;

@SuppressWarnings("unused")
public final class ZaloMicroGSupport {
    private static final String TAG = "AquaMicroG";
    private static final String CURRENT = "app.morphe.android.gms";
    private static final String LEGACY = "app.revanced.android.gms";
    private static volatile Provider selected;

    private static final class Provider {
        final String name;
        final String type;

        Provider(String name, String type) {
            this.name = name;
            this.type = type;
        }
    }
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private ZaloMicroGSupport() { }

    private static boolean enabled(Context context, String name) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(name, 0);
            return info.applicationInfo != null && info.applicationInfo.enabled;
        } catch (PackageManager.NameNotFoundException missing) {
            return false;
        } catch (RuntimeException failure) {
            Log.w(TAG, "Cannot check microG availability", failure);
            return false;
        }
    }

    // Use the authenticator registered by the selected build. Never enumerate user accounts.
    private static Provider resolve(Context context) {
        if (context == null) return null;
        boolean current = enabled(context, CURRENT);
        boolean legacy = enabled(context, LEGACY);
        if (!current && !legacy) return null;
        try {
            AuthenticatorDescription[] types = AccountManager.get(context).getAuthenticatorTypes();
            for (String name : new String[]{CURRENT, LEGACY}) {
                if (name.equals(CURRENT) ? !current : !legacy) continue;
                for (AuthenticatorDescription auth : types) {
                    if (name.equals(auth.packageName) && auth.type != null && !auth.type.isEmpty())
                        return new Provider(name, auth.type);
                }
            }
        } catch (RuntimeException unavailable) {
            Log.i(TAG, "Authenticator list unavailable, using package namespace");
        }
        return current ? new Provider(CURRENT, "app.morphe") : new Provider(LEGACY, "app.revanced");
    }

    // Keep account selection, Drive binding and service lookup on one provider.
    private static synchronized Provider provider() {
        if (selected == null) selected = resolve(ZaloEnv.appContext());
        return selected;
    }

    public static String packageName() {
        Provider provider = provider();
        return provider == null ? CURRENT : provider.name;
    }

    public static String accountType() {
        Provider provider = provider();
        return provider == null ? "app.morphe" : provider.type;
    }

    public static boolean checkGmsCore(Activity activity) {
        if (activity == null) return false;
        synchronized (ZaloMicroGSupport.class) {
            if (selected == null || !enabled(activity, selected.name)) selected = resolve(activity);
            if (selected != null) return true;
        }
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            try {
                boolean vietnamese = ZaloEnv.isVietnamese(activity);
                new AlertDialog.Builder(activity)
                    .setTitle(vietnamese ? "Cần bật microG" : "microG required")
                    .setMessage(vietnamese
                        ? "Để sao lưu và khôi phục Google Drive, hãy cài hoặc bật Morphe MicroG 8 hoặc microG-RE 7.6."
                        : "Install or enable Morphe MicroG 8 or legacy microG-RE 7.6 to use Google Drive backup and restore.")
                    .setNegativeButton(vietnamese ? "Hủy" : "Cancel", null)
                    .setPositiveButton(vietnamese ? "Cài đặt" : "Install", (dialog, which) ->
                        Browser.open(activity, "https://morphe.software/microg"))
                    .show();
            } catch (RuntimeException failure) {
                Log.w(TAG, "microG dialog failed", failure);
            }
        }
        return false;
    }

    private static String refreshMethodName() {
        return "S6";
    }

    public static void scheduleAccountRefresh(Object view, String accountName) {
        if (view == null || accountName == null || accountName.isEmpty()) return;
        WeakReference<Object> reference = new WeakReference<>(view);
        MAIN.postDelayed(() -> {
            Object target = reference.get();
            if (target == null) return;
            String methodName = refreshMethodName();
            try {
                Method refresh = target.getClass().getMethod(methodName, String.class);
                refresh.invoke(target, accountName);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                Log.w(TAG, "Account list refresh unavailable (" + methodName + ")", failure);
            }
        }, 250);
    }
}
