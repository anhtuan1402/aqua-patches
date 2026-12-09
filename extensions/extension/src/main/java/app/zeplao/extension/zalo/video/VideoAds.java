package app.zeplao.extension.zalo.video;

import app.zeplao.extension.zalo.settings.ZeplaoPrefs;
import app.zeplao.extension.zalo.shared.ZaloEnv;

/**
 * Stops Zalo Video from requesting ads. Each hooked trigger asks {@link #hide()} (or passes its
 * ad context / ad payload through a filter) and, when hiding, takes Zalo's own "no ad" path.
 */
@SuppressWarnings("unused")
public final class VideoAds {
    private VideoAds() { }

    public static boolean hide() {
        return ZeplaoPrefs.bool(ZaloEnv.appContext(), ZeplaoPrefs.HIDE_ZALO_VIDEO_ADS, ZeplaoPrefs.DEFAULT_HIDE_ZALO_VIDEO_ADS);
    }

    public static String filterContext(String context) {
        return hide() ? "" : context;
    }

    public static Object filterAdPayload(Object payload) {
        return hide() ? null : payload;
    }

    public static boolean blockZinstantRequest(String url) {
        return url != null && url.contains("/vsocial/ads/") && hide();
    }
}
