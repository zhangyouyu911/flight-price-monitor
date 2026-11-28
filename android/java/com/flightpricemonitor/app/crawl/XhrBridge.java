package com.flightpricemonitor.app.crawl;

import android.webkit.JavascriptInterface;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 注入脚本与 Java 之间的 XHR 响应中转。 */
public class XhrBridge {

    public static class Item {
        public final String url;
        public final String body;

        public Item(String url, String body) {
            this.url = url;
            this.body = body == null ? "" : body;
        }
    }

    private final Set<String> keys = Collections.synchronizedSet(new LinkedHashSet<String>());
    private final List<Item> items = Collections.synchronizedList(new ArrayList<Item>());

    public void reset(List<String> newKeys) {
        synchronized (items) {
            keys.clear();
            if (newKeys != null) {
                keys.addAll(newKeys);
            }
            items.clear();
            items.notifyAll();
        }
    }

    public boolean matches(String url) {
        if (url == null) {
            return false;
        }
        synchronized (keys) {
            for (String k : keys) {
                if (!k.isEmpty() && url.contains(k)) {
                    return true;
                }
            }
        }
        return false;
    }

    @JavascriptInterface
    public void onXhr(String url, String body) {
        if (!matches(url)) {
            return;
        }
        putDirect(url, body);
    }

    public void putDirect(String url, String body) {
        synchronized (items) {
            items.add(new Item(url, body));
            items.notifyAll();
        }
    }

    /** 等待任意一条响应，超时返回 false。 */
    public boolean awaitAny(long timeoutMs) throws InterruptedException {
        synchronized (items) {
            if (!items.isEmpty()) {
                return true;
            }
            items.wait(timeoutMs);
            return !items.isEmpty();
        }
    }

    public boolean hasItem() {
        synchronized (items) {
            return !items.isEmpty();
        }
    }

    public boolean containsUrl(String url) {
        synchronized (items) {
            for (Item it : items) {
                if (it.url.equals(url)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 是否已捕获到 URL 包含任一关键字的「可用」响应（非空、非限制空包）。 */
    public boolean hasUrlContainingAny(List<String> needles) {
        if (needles == null || needles.isEmpty()) {
            return false;
        }
        synchronized (items) {
            for (Item it : items) {
                if (it.url == null || it.body == null || it.body.isEmpty()) {
                    continue;
                }
                String body = it.body;
                String bodyLower = body.toLowerCase();
                if (bodyLower.contains("whaleguard")) {
                    continue;
                }
                // 去哪儿 1999 / 空业务包不算「优先接口已到」，继续等后续 touchInnerList
                if (body.contains("\"code\":1999") || body.contains("\"code\": 1999")
                        || body.contains("\"status\":1999") || body.contains("\"status\": 1999")) {
                    continue;
                }
                boolean useful = body.contains("minPrice")
                        || body.contains("\"qunar_slim\":[{")
                        || body.contains("fltitem")
                        || bodyContainsPriceSignal(body);
                if (!useful) {
                    continue;
                }
                for (String n : needles) {
                    if (n != null && !n.isEmpty() && it.url.contains(n)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean bodyContainsPriceSignal(String body) {
        return body.contains("tprice")
                || body.contains("\"price\"")
                || body.contains("lowestPrice")
                || body.contains("flgno");
    }

    public int size() {
        synchronized (items) {
            return items.size();
        }
    }

    public List<Item> snapshot() {
        synchronized (items) {
            return new ArrayList<>(items);
        }
    }
}
