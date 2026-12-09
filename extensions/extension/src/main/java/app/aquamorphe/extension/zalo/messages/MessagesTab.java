package app.aquamorphe.extension.zalo.messages;

import android.content.Context;
import android.util.Log;

import app.aquamorphe.extension.zalo.settings.AquaMorphePrefs;

/** Options that hide ad entries from the Messages tab list. */
@SuppressWarnings("unused")
public final class MessagesTab {
    private static final String TAG = "AquaMorpheMessagesTab";

    private MessagesTab() { }

    public static boolean isMessageAdsHidden(Context context) {
        return AquaMorphePrefs.bool(context, AquaMorphePrefs.HIDE_MESSAGE_ADS, AquaMorphePrefs.DEFAULT_HIDE_MESSAGE_ADS);
    }

    /** Asks Zalo to rebuild the Messages list so a changed option shows at once. */
    public static void refreshList() {
        try {
            Object repository = Class.forName("p8g").getMethod("w").invoke(null);
            repository.getClass().getMethod("M").invoke(repository);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            Log.w(TAG, "Messages refresh unavailable", failure);
        }
    }
}
