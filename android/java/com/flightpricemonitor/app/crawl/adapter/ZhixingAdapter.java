package com.flightpricemonitor.app.crawl.adapter;

import com.flightpricemonitor.app.crawl.DomOfferParser;
import com.flightpricemonitor.app.crawl.Offer;
import com.flightpricemonitor.app.crawl.ParseUtil;
import com.flightpricemonitor.app.crawl.PlatformAdapter;
import com.flightpricemonitor.app.crawl.WebViewFetcher;
import com.flightpricemonitor.app.crawl.XhrBridge;
import com.flightpricemonitor.app.data.Config;

import java.util.Arrays;
import java.util.List;

/**
 * 智行：与同程同源体系（suanya / ly），匿名 H5 可查。
 * 优先读取 book1/flights，失败再解析正文。
 */
public class ZhixingAdapter implements PlatformAdapter {

    private final TongchengAdapter tongcheng = new TongchengAdapter();

    @Override
    public String key() {
        return "zhixing";
    }

    @Override
    public String label() {
        return "智行";
    }

    @Override
    public String userAgent() {
        return WebViewFetcher.MOBILE_UA;
    }

    @Override
    public List<String> xhrKeys() {
        return Arrays.asList("flightbffv2/book1/flights", "flights", "flight");
    }

    @Override
    public long waitMs() {
        return 5000L;
    }

    @Override
    public String buildUrl(Config.Leg leg) {
        // 智行=同程系；suanya 旧入口已 404，直接走已验证的 m.ly.com book1
        return tongcheng.buildUrl(leg);
    }

    @Override
    public String buildAltUrl(Config.Leg leg) {
        return null;
    }

    @Override
    public List<Offer> parse(List<XhrBridge.Item> captured, String domText, Config.Leg leg) {
        List<Offer> out = tongcheng.parse(captured, domText, leg);
        if (!out.isEmpty()) {
            return out;
        }
        if (out.isEmpty()) {
            out.addAll(DomOfferParser.parse(domText, ""));
        }
        return out;
    }
}
