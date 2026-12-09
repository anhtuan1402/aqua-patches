package app.aquamorphe.extension.zalo.ui;

import app.aquamorphe.extension.zalo.settings.AquaMorphePrefs;
import app.aquamorphe.extension.zalo.shared.ZaloEnv;

/** Controls visibility of optional Zalo navigation tabs (Discovery, Zalo Video, Timeline). */
@SuppressWarnings("unused")
public final class NavTabs {
    private NavTabs() { }

    public static boolean filterDiscoveryTab(boolean original) {
        if (!original) return false;
        return !AquaMorphePrefs.bool(
            ZaloEnv.appContext(),
            AquaMorphePrefs.HIDE_DISCOVERY_TAB,
            AquaMorphePrefs.DEFAULT_HIDE_DISCOVERY_TAB
        );
    }

    public static boolean filterTimelineTab(boolean original) {
        if (!original) return false;
        return !AquaMorphePrefs.bool(
            ZaloEnv.appContext(),
            AquaMorphePrefs.HIDE_TIMELINE_TAB,
            AquaMorphePrefs.DEFAULT_HIDE_TIMELINE_TAB
        );
    }

    public static boolean isVideoTabHidden() {
        return AquaMorphePrefs.bool(
            ZaloEnv.appContext(),
            AquaMorphePrefs.HIDE_VIDEO_TAB,
            AquaMorphePrefs.DEFAULT_HIDE_VIDEO_TAB
        );
    }
}
