package com.flightpricemonitor.app.crawl;

import com.flightpricemonitor.app.data.Config;

import java.util.Collections;
import java.util.List;

/** 平台适配器：负责构造页面 URL 与解析 XHR。 */
public interface PlatformAdapter {

    String key();

    String label();

    String userAgent();

    List<String> xhrKeys();

    String buildUrl(Config.Leg leg);

    List<Offer> parse(List<XhrBridge.Item> captured, String domText, Config.Leg leg);

    /**
     * 优先等待的 XHR 关键字。若非空，抓取器不会因为其它次要接口先返回就提前结束。
     * 例如携程日历会先回来，但航班明细在 flightListSearchForH5。
     */
    default List<String> preferredXhrKeys() {
        return Collections.emptyList();
    }

    /** 页面等待上限（毫秒）。拿到目标 XHR 后会提前结束。 */
    default long waitMs() {
        return 8000L;
    }

    /**
     * 是否优先走 HTTP 直连（航司公开最低价等，无需 WebView、无需登录）。
     */
    default boolean prefersHttp() {
        return false;
    }

    /** HTTP 直连查询；仅当 {@link #prefersHttp()} 为 true 时由引擎调用。 */
    default List<Offer> fetchHttp(Config.Leg leg) {
        return Collections.emptyList();
    }

    /**
     * 主入口失败后的备用页面 URL；默认 null 表示仍用 {@link #buildUrl}。
     * 可换成桌面站 / 另一套 H5 入口提高命中率。
     */
    default String buildAltUrl(Config.Leg leg) {
        return null;
    }

    /** 主入口无价时是否再试备用页。航司官网双开几乎必空，默认开、航司可关。 */
    default boolean tryAltOnFail() {
        return true;
    }

    /**
     * 备用查询用的 UA。默认与主 UA 不同：主用系统 UA 时改用 Android Chrome。
     */
    default String altUserAgent() {
        String primary = userAgent();
        if (primary == null || primary.isEmpty()
                || WebViewFetcher.SYSTEM_UA.equals(primary)) {
            return WebViewFetcher.ANDROID_UA;
        }
        if (WebViewFetcher.ANDROID_UA.equals(primary)
                || WebViewFetcher.MOBILE_UA.equals(primary)) {
            return WebViewFetcher.DESKTOP_UA;
        }
        return WebViewFetcher.ANDROID_UA;
    }
}
