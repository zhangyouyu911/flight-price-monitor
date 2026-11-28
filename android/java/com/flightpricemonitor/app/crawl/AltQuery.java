package com.flightpricemonitor.app.crawl;

import com.flightpricemonitor.app.data.Config;

import java.util.Collections;
import java.util.List;

/**
 * 备用查询：优先直连公开最低价（约 1～2 秒），不再默认整页重试，避免把耗时翻倍。
 */
public final class AltQuery {

    public interface Logger {
        void log(String line);
    }

    private AltQuery() {
    }

    public static List<Offer> run(Config.Leg leg, PlatformAdapter adapter,
                                  WebViewFetcher fetcher, Logger logger) {
        return runFast(leg, logger);
    }

    /** 快速补价：只走 HTTP 公开源。 */
    public static List<Offer> runFast(Config.Leg leg, Logger logger) {
        if (leg == null) {
            return Collections.emptyList();
        }
        try {
            log(logger, "备用直连：公开最低价参考源");
            long t0 = System.currentTimeMillis();
            List<Offer> httpOffers = HttpAltQuery.query(leg);
            long ms = System.currentTimeMillis() - t0;
            if (httpOffers != null && !httpOffers.isEmpty()) {
                log(logger, "备用直连命中 · " + ms + "ms · ¥"
                        + String.format(java.util.Locale.CHINA, "%.0f", httpOffers.get(0).price));
                return httpOffers;
            }
            log(logger, "备用直连无结果 · " + ms + "ms");
        } catch (Throwable t) {
            log(logger, "备用直连未成功：" + safeMsg(t));
        }
        return Collections.emptyList();
    }

    private static void log(Logger logger, String line) {
        if (logger != null && line != null) {
            logger.log(line);
        }
    }

    private static String safeMsg(Throwable t) {
        if (t == null || t.getMessage() == null || t.getMessage().isEmpty()) {
            return "未知错误";
        }
        return t.getMessage();
    }
}
