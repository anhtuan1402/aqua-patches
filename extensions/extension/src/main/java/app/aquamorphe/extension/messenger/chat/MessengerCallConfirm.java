package app.aquamorphe.extension.messenger.chat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import app.aquamorphe.extension.messenger.settings.MessengerPrefs;
import app.aquamorphe.extension.messenger.shared.MessengerEnv;

/**
 * Intercepts outgoing Messenger voice/video calls and shows a confirmation dialog before
 * proceeding. Returns a Guava SettableFuture completed with either the real call outcome
 * (on Confirm) or CallStartOutcome(CALL_ABORTED) (on Cancel).
 */
@SuppressWarnings("unused")
public final class MessengerCallConfirm {
    private static final String TAG = "AquaMorpheMsgCall";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadLocal<Boolean> BYPASS = new ThreadLocal<>();
    private static final Executor DIRECT_EXECUTOR = Runnable::run;

    private MessengerCallConfirm() { }

    public static boolean isEnabled(Context context) {
        return MessengerPrefs.bool(
            context,
            MessengerPrefs.CONFIRM_BEFORE_CALLING,
            MessengerPrefs.DEFAULT_CONFIRM_BEFORE_CALLING
        );
    }

    /**
     * Called at the entry of the RTC call-launcher method.
     *
     * @return a SettableFuture if intercepted (caller must return it immediately), or null to let
     *         the original call proceed normally.
     */
    public static Object interceptCall(
        Object launcher,
        Context context,
        Object fbUserSession,
        Object callStartParams,
        String launchMethodName,
        String videoFieldName
    ) {
        if (Boolean.TRUE.equals(BYPASS.get())) return null;
        if (launcher == null || callStartParams == null) return null;
        if (!isEnabled(context)) return null;

        Activity activity = MessengerEnv.activityOf(context);
        if (activity == null) activity = MessengerEnv.currentActivity();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return null;
        }

        Object settableFuture = createSettableFuture();
        if (settableFuture == null) return null;

        boolean isVideo = readBooleanField(callStartParams, videoFieldName);
        Activity dialogActivity = activity;

        MAIN.post(() -> showConfirmDialog(
            dialogActivity,
            launcher,
            context,
            fbUserSession,
            callStartParams,
            launchMethodName,
            isVideo,
            settableFuture
        ));
        return settableFuture;
    }

    private static void showConfirmDialog(
        Activity activity,
        Object launcher,
        Context context,
        Object fbUserSession,
        Object callStartParams,
        String launchMethodName,
        boolean isVideo,
        Object settableFuture
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            completeCancelled(settableFuture);
            return;
        }

        boolean vi = MessengerEnv.isVietnamese(activity);
        String title = isVideo
            ? (vi ? "Xác nhận cuộc gọi video" : "Confirm Video Call")
            : (vi ? "Xác nhận cuộc gọi thoại" : "Confirm Voice Call");
        String message = isVideo
            ? (vi ? "Bạn có muốn bắt đầu cuộc gọi video này không?" : "Start this video call?")
            : (vi ? "Bạn có muốn bắt đầu cuộc gọi thoại này không?" : "Start this voice call?");
        String callLabel = vi ? "Gọi ngay" : "Call";
        String cancelLabel = vi ? "Hủy" : "Cancel";

        AtomicBoolean decided = new AtomicBoolean(false);
        try {
            new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(callLabel, (d, w) -> {
                    if (decided.compareAndSet(false, true)) {
                        proceedCall(launcher, context, fbUserSession, callStartParams, launchMethodName, settableFuture);
                    }
                })
                .setNegativeButton(cancelLabel, (d, w) -> {
                    if (decided.compareAndSet(false, true)) {
                        completeCancelled(settableFuture);
                    }
                })
                .setOnCancelListener(d -> {
                    if (decided.compareAndSet(false, true)) {
                        completeCancelled(settableFuture);
                    }
                })
                .show();
        } catch (Throwable failure) {
            Log.w(TAG, "Failed to display call confirmation dialog", failure);
            if (decided.compareAndSet(false, true)) {
                proceedCall(launcher, context, fbUserSession, callStartParams, launchMethodName, settableFuture);
            }
        }
    }

    private static void proceedCall(
        Object launcher,
        Context context,
        Object fbUserSession,
        Object callStartParams,
        String launchMethodName,
        Object settableFuture
    ) {
        try {
            Method target = findLaunchMethod(launcher.getClass(), launchMethodName);
            if (target == null) {
                completeCancelled(settableFuture);
                return;
            }
            Object realFuture;
            BYPASS.set(Boolean.TRUE);
            try {
                realFuture = target.invoke(launcher, context, fbUserSession, callStartParams);
            } finally {
                BYPASS.remove();
            }
            forwardFuture(realFuture, settableFuture);
        } catch (Throwable failure) {
            Log.w(TAG, "Failed to re-invoke call launcher", failure);
            completeCancelled(settableFuture);
        }
    }

    private static Method findLaunchMethod(Class<?> cls, String name) {
        for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().equals(name)) continue;
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 3
                && Context.class.isAssignableFrom(params[0])
                && params[2].getName().equals("com.facebook.rtc.interfaces.RtcCallStartParams")) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    private static void forwardFuture(Object realFuture, Object settableFuture) {
        if (realFuture == null) {
            completeCancelled(settableFuture);
            return;
        }
        try {
            Method addListener = realFuture.getClass().getMethod("addListener", Runnable.class, Executor.class);
            Runnable relay = () -> {
                try {
                    Object value = ((Future<?>) realFuture).get();
                    setFutureValue(settableFuture, value);
                } catch (Throwable t) {
                    setFutureException(settableFuture, t);
                }
            };
            addListener.invoke(realFuture, relay, DIRECT_EXECUTOR);
        } catch (Throwable failure) {
            completeCancelled(settableFuture);
        }
    }

    private static Object createSettableFuture() {
        try {
            Class<?> cls = Class.forName("com.google.common.util.concurrent.SettableFuture");
            Method create = cls.getMethod("create");
            return create.invoke(null);
        } catch (Throwable failure) {
            Log.w(TAG, "SettableFuture unavailable", failure);
            return null;
        }
    }

    private static void completeCancelled(Object settableFuture) {
        Object outcome = createAbortedOutcome();
        setFutureValue(settableFuture, outcome);
    }

    private static Object createAbortedOutcome() {
        try {
            Class<?> outcomeCls = Class.forName("com.facebook.rtc.launch.CallStartOutcome");
            for (Constructor<?> ctor : outcomeCls.getDeclaredConstructors()) {
                Class<?>[] params = ctor.getParameterTypes();
                if (params.length == 2 && params[0].isEnum() && params[1] == String.class) {
                    Object[] constants = params[0].getEnumConstants();
                    Object aborted = null;
                    if (constants != null) {
                        for (Object c : constants) {
                            String n = ((Enum<?>) c).name();
                            if ("CALL_ABORTED".equals(n) || n.contains("ABORT")) {
                                aborted = c;
                                break;
                            }
                        }
                        if (aborted == null && constants.length > 0) {
                            aborted = constants[constants.length - 1];
                        }
                    }
                    ctor.setAccessible(true);
                    return ctor.newInstance(aborted, "aquamorphe_cancelled");
                }
            }
        } catch (Throwable failure) {
            Log.w(TAG, "Unable to construct CallStartOutcome(CALL_ABORTED)", failure);
        }
        return null;
    }

    private static void setFutureValue(Object settableFuture, Object value) {
        try {
            Method set = settableFuture.getClass().getMethod("set", Object.class);
            set.invoke(settableFuture, value);
        } catch (Throwable ignored) {
            // Already completed.
        }
    }

    private static void setFutureException(Object settableFuture, Throwable t) {
        try {
            Method setEx = settableFuture.getClass().getMethod("setException", Throwable.class);
            setEx.invoke(settableFuture, t);
        } catch (Throwable ignored) {
            // Already completed.
        }
    }

    private static boolean readBooleanField(Object target, String fieldName) {
        if (target == null || fieldName == null || fieldName.isEmpty()) return false;
        try {
            Field f = target.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            return f.getBoolean(target);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
