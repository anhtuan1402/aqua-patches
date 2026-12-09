package app.aquamorphe.extension.zalo.update;

import app.aquamorphe.extension.zalo.settings.AquaMorphePrefs;
import app.aquamorphe.extension.zalo.shared.ZaloEnv;

/** Blocks Zalo's built-in app update prompts and update notifications when enabled. */
@SuppressWarnings("unused")
public final class UpdateBlocker {
    private UpdateBlocker() { }

    public static boolean isUpdatePopupDisabled() {
        return AquaMorphePrefs.bool(
            ZaloEnv.appContext(),
            AquaMorphePrefs.DISABLE_UPDATE_POPUPS,
            AquaMorphePrefs.DEFAULT_DISABLE_UPDATE_POPUPS
        );
    }

    /** Returns null to skip Play Core in-app update check when update blocking is active. */
    public static Object filterAppUpdateManager(Object manager) {
        return isUpdatePopupDisabled() ? null : manager;
    }
}
