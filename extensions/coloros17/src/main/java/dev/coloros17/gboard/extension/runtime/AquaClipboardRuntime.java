package dev.coloros17.gboard.extension.runtime;

import android.content.Context;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.util.WeakHashMap;
import dev.coloros17.gboard.extension.theme.ColorOs17Prefs;

public final class AquaClipboardRuntime {
    private static volatile Context app;
    private static final WeakHashMap<TextView,Integer> originalLines = new WeakHashMap<>();

    private AquaClipboardRuntime() {}

    // Markers changed at patch time only after all required injection sites match.
    public static boolean hasLength() { return false; }
    public static boolean hasRetention() { return false; }
    public static boolean hasPreview() { return false; }

    public static void setAppContext(Context context) {
        if (context != null && app == null) app = context.getApplicationContext();
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    public static void initOwner(Object receiver) {
        if (app != null || receiver == null) return;
        try {
            Object owner = "frc".equals(receiver.getClass().getName()) ? field(receiver, "a") : receiver;
            setAppContext((Context)field(owner, "b"));
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    private static ColorOs17Prefs.Config settings() {
        Context ctx = app;
        return ctx != null && ColorOs17Prefs.isUserUnlocked(ctx) ? ColorOs17Prefs.snapshot(ctx) : null;
    }

    public static long resolveCharLimit(long stock) {
        try {
            ColorOs17Prefs.Config c = settings();
            if (c != null && c.clipboardLimitEnabled && c.clipboardCharLimit > 0) return c.clipboardCharLimit;
        } catch (RuntimeException ignored) {}
        return stock;
    }

    static long adjust(long stock, boolean enabled, int hours, long now) {
        if (!enabled || hours < 0 || hours > 8760 || (stock != 3600000L && stock != -3600000L)) return stock;
        // A zero cutoff includes every non-negative timestamp without overflowing subtraction.
        long millis = hours == 0 ? now : hours * 3600000L;
        return stock < 0 ? -millis : millis;
    }

    public static long duration(long stock) {
        try {
            ColorOs17Prefs.Config c = settings();
            if (c != null) return adjust(stock, c.clipboardEnhanceEnabled, c.clipboardRetentionHours, System.currentTimeMillis());
        } catch (RuntimeException ignored) {}
        return stock;
    }

    public static void preview(Object adapter, Object holder) {
        if (holder == null || !"fsa".equals(holder.getClass().getName())) return;
        try {
            if (app == null) setAppContext((Context)field(adapter, "e"));
            TextView text = (TextView)field(holder, "t");
            if (text == null) return;
            ColorOs17Prefs.Config c = settings();
            if (c != null && c.clipboardEnhanceEnabled) {
                if (!originalLines.containsKey(text)) originalLines.put(text, text.getMaxLines());
                text.setMaxLines(c.clipboardPreviewLines);
            } else {
                Integer old = originalLines.remove(text);
                if (old != null) text.setMaxLines(old < 0 ? Integer.MAX_VALUE : old);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }
}
