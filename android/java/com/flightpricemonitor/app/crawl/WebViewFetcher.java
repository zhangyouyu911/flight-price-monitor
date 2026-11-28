package com.flightpricemonitor.app.crawl;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 统一抓取器：用一个隐藏的 1×1 WebView 加载 H5 页面，
 * 通过注入脚本读取目标 XHR 响应；未读取到的 GET 请求再用原生请求补抓。
 */
public class WebViewFetcher {

    public static final String MOBILE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 "
                    + "(KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1";
    public static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    public static final String ANDROID_UA =
            "Mozilla/5.0 (Linux; Android 13; SM-G9910) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.6778.260 Mobile Safari/537.36";

    /** 传空字符串表示保留系统 WebView 默认 UA（避免 UA 与内核不一致导致页面拒绝响应）。 */
    public static final String SYSTEM_UA = "";

    public static class Result {
        public List<XhrBridge.Item> captured = new ArrayList<>();
        public String domText = "";
        public String error = "";
    }

    private static class Req {
        final String url;
        final String method;

        Req(String url, String method) {
            this.url = url;
            this.method = method;
        }
    }

    private final Context app;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final XhrBridge bridge = new XhrBridge();
    private final List<Req> intercepted = Collections.synchronizedList(new ArrayList<Req>());
    /** 本轮抓取内已预热过的站点，避免每条航线重复打开首页。 */
    private final Set<String> warmedOrigins = new LinkedHashSet<>();

    private WebView webView;
    private FrameLayout overlay;
    private boolean attached;
    private String pageReferer = "";

    public WebViewFetcher(Context context) {
        this.app = context.getApplicationContext();
    }

    /** 加载页面并等待目标 XHR。 */
    public Result fetch(String url, List<String> keys, String ua, long waitMs) {
        return fetch(url, keys, Collections.<String>emptyList(), ua, waitMs);
    }

    /**
     * @param preferredKeys 优先等这些接口；有配置时，不会因次要接口先返回而提前结束。
     */
    public Result fetch(String url, List<String> keys, List<String> preferredKeys,
                        String ua, long waitMs) {
        Result result = new Result();
        pageReferer = url;
        final List<String> preferred = preferredKeys == null
                ? Collections.<String>emptyList() : preferredKeys;
        try {
            prepare(ua, keys);
        } catch (Throwable t) {
            result.error = "网页组件初始化失败：" + t.getMessage();
            return result;
        }

        // 轻量清空，缩短串扰隔离等待（原 400ms）
        mainHandler.post(() -> {
            try {
                if (webView != null) {
                    webView.stopLoading();
                    webView.loadUrl("about:blank");
                }
            } catch (Throwable ignored) {
            }
        });
        try {
            Thread.sleep(120);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        // 携程列表对直跳敏感：同站点本轮只预热一次（多日期不再每次 +3s）
        if (shouldWarmup(url)) {
            String origin = originOf(url);
            if (!origin.isEmpty() && !warmedOrigins.contains(origin)) {
                final CountDownLatch warmLatch = new CountDownLatch(1);
                mainHandler.post(() -> {
                    try {
                        if (webView != null) {
                            webView.loadUrl(origin + "/");
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        warmLatch.countDown();
                    }
                });
                try {
                    warmLatch.await(1200, TimeUnit.MILLISECONDS);
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                warmedOrigins.add(origin);
                bridge.reset(keys);
                intercepted.clear();
            }
        }

        mainHandler.post(() -> {
            try {
                webView.loadUrl(url);
            } catch (Throwable ignored) {
            }
        });

        long start = System.currentTimeMillis();
        long firstItemAt = 0;
        long preferredAt = 0;
        long lastAction = 0;
        while (true) {
            long now = System.currentTimeMillis();
            if (now - start >= waitMs) {
                break;
            }
            boolean any;
            try {
                any = bridge.awaitAny(200);
            } catch (InterruptedException e) {
                break;
            }
            if (any && firstItemAt == 0) {
                firstItemAt = System.currentTimeMillis();
            }
            boolean hasPreferred = !preferred.isEmpty() && bridge.hasUrlContainingAny(preferred);
                if (hasPreferred) {
                if (preferredAt == 0) {
                    preferredAt = System.currentTimeMillis();
                }
                // 优先接口已到：去哪儿常连发多次 touchInnerList，多等一会收齐明细
                if (now - preferredAt >= 2500) {
                    break;
                }
            } else if (preferred.isEmpty() && firstItemAt > 0 && now - firstItemAt >= 600) {
                // 任意目标数据到达后尽快结束
                break;
            }
            if (now - lastAction > 800) {
                lastAction = now;
                scrollAndHook(keys);
            }
        }

        result.domText = evalString("document.body ? document.body.innerText : ''");
        replayGet(ua);
        result.captured = bridge.snapshot();
        if (result.captured.isEmpty() && result.domText.isEmpty()) {
            result.error = "页面未返回报价（可能访问受限或需要登录）";
        }
        return result;
    }

    public void close() {
        final CountDownLatch latch = new CountDownLatch(1);
        mainHandler.post(() -> {
            try {
                if (overlay != null && attached) {
                    try {
                        android.view.WindowManager wm = (android.view.WindowManager)
                                app.getSystemService(Context.WINDOW_SERVICE);
                        if (wm != null) {
                            wm.removeView(overlay);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                overlay = null;
                attached = false;
                if (webView != null) {
                    try {
                        webView.stopLoading();
                        webView.loadUrl("about:blank");
                        webView.destroy();
                    } catch (Throwable ignored) {
                    }
                }
                webView = null;
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
    }

    private void prepare(final String ua, List<String> keys) throws Exception {
        intercepted.clear();
        bridge.reset(keys);
        keyList = new ArrayList<>(keys);

        final CountDownLatch latch = new CountDownLatch(1);
        final Throwable[] error = new Throwable[1];
        mainHandler.post(() -> {
            try {
                if (webView == null) {
                    createWebView();
                }
                // 空 UA：显式使用系统默认，保证与 WebView 内核版本一致
                if (ua == null || ua.isEmpty()) {
                    try {
                        webView.getSettings().setUserAgentString(
                                WebSettings.getDefaultUserAgent(app));
                    } catch (Throwable t) {
                        webView.getSettings().setUserAgentString(null);
                    }
                } else {
                    webView.getSettings().setUserAgentString(ua);
                }
                attachOverlay();
                webView.evaluateJavascript(hookJs(keys), null);
            } catch (Throwable t) {
                error[0] = t;
            } finally {
                latch.countDown();
            }
        });
        if (!latch.await(15, TimeUnit.SECONDS)) {
            throw new Exception("创建 WebView 超时");
        }
        if (error[0] != null) {
            throw new Exception(error[0]);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void createWebView() {
        webView = new WebView(app);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        if (Build.VERSION.SDK_INT >= 21) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        CookieManager.getInstance().setAcceptCookie(true);
        try {
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
        } catch (Throwable ignored) {
        }
        webView.addJavascriptInterface(bridge, "AndroidBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                view.evaluateJavascript(hookJs(currentKeys()), null);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(hookJs(currentKeys()), null);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                try {
                    String u = request.getUrl().toString();
                    String method = request.getMethod();
                    if (bridge.matches(u) && !containsReq(u)) {
                        intercepted.add(new Req(u, method == null ? "GET" : method));
                    }
                } catch (Throwable ignored) {
                }
                return null;
            }
        });
        webView.setWebChromeClient(new WebChromeClient());
    }

    private volatile List<String> keyList = new ArrayList<>();

    private List<String> currentKeys() {
        return keyList;
    }

    private void attachOverlay() {
        if (attached) {
            return;
        }
        if (!Settings.canDrawOverlays(app)) {
            return;
        }
        android.view.WindowManager wm = (android.view.WindowManager)
                app.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) {
            return;
        }
        // 保持真实视口尺寸方便 H5 渲染，但整窗移出屏幕，避免全屏近透明层挡住操作/无障碍树
        android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
        int w = Math.max(dm.widthPixels, 720);
        int h = Math.max(dm.heightPixels, 1280);
        FrameLayout container = new FrameLayout(app);
        container.setAlpha(0f);
        if (webView.getParent() instanceof ViewGroup) {
            ((ViewGroup) webView.getParent()).removeView(webView);
        }
        container.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                w, h,
                android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = w + 64;
        lp.y = 0;
        try {
            wm.addView(container, lp);
            overlay = container;
            attached = true;
        } catch (Throwable ignored) {
        }
    }

    private void scrollAndHook(List<String> keys) {
        keyList = keys;
        mainHandler.post(() -> {
            try {
                if (webView == null) {
                    return;
                }
                webView.evaluateJavascript(hookJs(keys), null);
                webView.evaluateJavascript(
                        "window.scrollTo(0, (document.body ? document.body.scrollHeight : 2000));", null);
            } catch (Throwable ignored) {
            }
        });
    }

    private String evalString(String js) {
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] out = new String[]{null};
        mainHandler.post(() -> {
            try {
                if (webView != null) {
                    webView.evaluateJavascript(js, value -> {
                        out[0] = value;
                        latch.countDown();
                    });
                    return;
                }
            } catch (Throwable ignored) {
            }
            latch.countDown();
        });
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        String raw = out[0];
        if (raw == null || "null".equals(raw) || raw.isEmpty()) {
            return "";
        }
        try {
            return new JSONArray("[" + raw + "]").optString(0, "");
        } catch (Exception e) {
            return "";
        }
    }

    /** 补齐没有被 JS 钩子捕获到的 GET 请求。 */
    private void replayGet(String ua) {
        List<Req> copy;
        synchronized (intercepted) {
            copy = new ArrayList<>(intercepted);
        }
        Set<String> seen = new LinkedHashSet<>();
        for (Req req : copy) {
            if (!"GET".equalsIgnoreCase(req.method)) {
                continue;
            }
            if (!seen.add(req.url) || bridge.containsUrl(req.url)) {
                continue;
            }
            try {
                String body = httpGet(req.url, ua);
                if (body != null && !body.isEmpty()) {
                    bridge.putDirect(req.url, body);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private String httpGet(String url, String ua) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", ua);
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            if (!pageReferer.isEmpty()) {
                conn.setRequestProperty("Referer", pageReferer);
            }
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null && !cookie.isEmpty()) {
                conn.setRequestProperty("Cookie", cookie);
            }
            int code = conn.getResponseCode();
            if (code >= 400) {
                return null;
            }
            InputStream is = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = is.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
                if (total > 3_000_000) {
                    break;
                }
            }
            is.close();
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    private boolean containsReq(String url) {
        synchronized (intercepted) {
            for (Req r : intercepted) {
                if (r.url.equals(url)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean shouldWarmup(String url) {
        if (url == null) {
            return false;
        }
        String u = url.toLowerCase();
        return u.contains("ctrip.com") || u.contains("tripcdn.com")
                || u.contains("touch.qunar.com") || u.contains("flight.qunar.com");
    }

    private static String originOf(String url) {
        try {
            URL u = new URL(url);
            return u.getProtocol() + "://" + u.getHost();
        } catch (Exception e) {
            return "";
        }
    }

    private static String hookJs(List<String> keys) {
        // 大响应经 JavascriptInterface 会被截断：携程/去哪儿均在 JS 侧压成 slim 再回传。
        return "(function(){if(window.__jpHook){return;}window.__jpHook=true;"
                + "var keys=" + new JSONArray(keys).toString() + ";"
                + "function m(u){if(!u){return false;}for(var i=0;i<keys.length;i++){"
                + "if(String(u).indexOf(keys[i])>=0){return true;}}return false;}"
                + "function slimCtrip(t){try{var o=JSON.parse(t);var arr=o.fltitem||(o.data&&o.data.fltitem)||[];"
                + "if(!arr.length){return null;}var slim=[];"
                + "function hm(s){s=String(s||'');var m=s.match(/(\\d{2}:\\d{2})/);return m?m[1]:'';}"
                + "function mins(a,b){a=hm(a);b=hm(b);if(!a||!b){return 0;}"
                + "var pa=a.split(':'),pb=b.split(':');var x=+pa[0]*60+(+pa[1]),y=+pb[0]*60+(+pb[1]);"
                + "if(y<x){y+=24*60;}return y-x;}"
                + "function shortAp(n){n=String(n||'').trim();"
                + "if(n.indexOf('国际机场')===n.length-4&&n.length>4){n=n.slice(0,-4);}"
                + "else if(n.indexOf('机场')===n.length-2&&n.length>2){n=n.slice(0,-2);}return n;}"
                + "for(var i=0;i<arr.length;i++){var f=arr[i]||{};var list=f.mutilstn||[];var segs=list.length||1;"
                + "var seg=list[0]||{};var bas=seg.basinfo||{};var date=seg.dateinfo||{};"
                + "var flgnos=[],stops=[],legs=[],firstDep='',lastArr='',prevArr='',lay=0;"
                + "for(var si=0;si<list.length;si++){var sg=list[si]||{};var bi=sg.basinfo||{};var di=sg.dateinfo||{};"
                + "var fn=bi.crerflgno||bi.flgno||'';if(fn){flgnos.push(fn);}"
                + "var dep=di.ddate||di.dtime||'';var arv=di.adate||di.atime||'';"
                + "var lm=mins(dep,arv);if(lm>0){legs.push(lm);}"
                + "if(si===0){firstDep=dep;}else{"
                + "var sn=shortAp(bi.dportname||bi.dcityname||bi.dport||'');"
                + "if(!sn){var pb=(list[si-1]||{}).basinfo||{};sn=shortAp(pb.aportname||pb.acityname||pb.aport||'');}"
                + "if(sn){stops.push(sn);}lay+=mins(prevArr,dep);}"
                + "lastArr=arv;prevArr=arv;}"
                + "var pols=f.policyinfo||[];"
                + "for(var j=0;j<pols.length;j++){var p=pols[j]||{};var q=p.quantity;"
                + "if(p.tprice==null||q==null||q===0){continue;}"
                + "var cabin='';var notes=p.fnotelst||[];"
                + "for(var k=0;k<notes.length;k++){if(notes[k]&&(notes[k].notetype==4||String(notes[k].notecnt||'').indexOf('舱')>=0)){cabin=notes[k].notecnt||'';break;}}"
                + "var trip=segs>1?('中转'+(segs-1)+'次'):'直飞';"
                + "var dur=mins(firstDep||date.ddate,lastArr||date.adate);"
                + "slim.push({flgno:bas.crerflgno||bas.flgno||'',flgnos:flgnos.join('/'),"
                + "air:bas.airname||bas.crerairlinecode||bas.aircode||'',"
                + "ddate:firstDep||date.ddate||'',adate:date.adate||'',ladate:lastArr||date.adate||'',"
                + "cabin:cabin,segs:segs,trip:trip,stops:stops.join('/'),dur:dur,lay:lay,"
                + "legs:legs.join('/'),tprice:p.tprice,quantity:q});}}"
                + "return JSON.stringify({fltitem_slim:slim});}catch(e){return null;}}"
                + "function slimQunar(t){try{var o=JSON.parse(t);var data=o.data;"
                + "if(typeof data==='string'){try{data=JSON.parse(data);}catch(e1){data=null;}}"
                + "if(!data||typeof data!=='object'){"
                + "if(o&&(o.bstatus||o.code!=null)){return JSON.stringify({bstatus:o.bstatus||{},code:o.code,qunar_slim:[]});}"
                + "return null;}"
                + "var slim=[],seen={};"
                + "function walk(n){if(!n||typeof n!=='object'){return;}"
                + "if(Object.prototype.toString.call(n)==='[object Array]'){"
                + "for(var i=0;i<n.length;i++){walk(n[i]);}return;}"
                + "var mp=n.minPrice;if(mp!=null){mp=Number(mp);}"
                + "if(mp>=100&&mp<=50000){var b=n.binfo||n.binfo1||{};"
                + "var code=String(n.code||n.flightKey||b.code||'');"
                + "var key=code+'|'+mp;if(!seen[key]){seen[key]=1;"
                + "slim.push({minPrice:mp,code:code,"
                + "binfo:{depTime:b.depTime||b.dptTime||'',arrTime:b.arrTime||'',"
                + "name:b.name||b.airways||'',flightType:b.flightType||'',"
                + "carrierSimpleName:b.carrierSimpleName||'',cabinDegree:b.cabinDegree||'',"
                + "stopCity:b.stopCity||b.transCity||'',stops:b.stops||b.stopCities||n.stops||[],"
                + "flightTime:b.flightTime||n.duration||0,crossTime:b.crossTime||b.stopTime||0},"
                + "cabin:n.cabin||(n.ext&&(n.ext.cabin||n.ext.cabinName))||''});}}"
                + "for(var k in n){if(n.hasOwnProperty(k)&&typeof n[k]==='object'){walk(n[k]);}}}"
                + "walk(data);"
                + "if(!slim.length&&data.minPrice!=null){slim.push({minPrice:Number(data.minPrice),code:'',binfo:{},cabin:''});}"
                + "return JSON.stringify({bstatus:o.bstatus||{},code:o.code,qunar_slim:slim,minPrice:data.minPrice});"
                + "}catch(e){return null;}}"
                + "function s(u,t){try{var body=String(t||'');"
                + "if(u&&u.indexOf('flightListSearchForH5')>=0&&body.length>80000){"
                + "var slim=slimCtrip(body);if(slim){body=slim;}}"
                + "if(u&&u.indexOf('touchInnerList')>=0){"
                + "var sq=slimQunar(body);if(sq){body=sq;}}"
                + "if(window.AndroidBridge){AndroidBridge.onXhr(u,body);}}catch(e){}}"
                + "var o=XMLHttpRequest.prototype.open,d=XMLHttpRequest.prototype.send;"
                + "XMLHttpRequest.prototype.open=function(mt,u){this.__jpu=u;return o.apply(this,arguments);};"
                + "XMLHttpRequest.prototype.send=function(){var x=this;"
                + "x.addEventListener('readystatechange',function(){if(x.readyState===4){"
                + "if(m(x.__jpu)){try{s(x.__jpu,x.responseText);}catch(e){}}}});return d.apply(this,arguments);};"
                + "if(window.fetch){var f=window.fetch;window.fetch=function(){var a=arguments[0];"
                + "var u=(typeof a==='string')?a:((a&&a.url)||'');return f.apply(this,arguments).then(function(r){"
                + "try{if(m(u)){r.clone().text().then(function(t){s(u,t);});}}catch(e){}return r;});};}"
                + "})();";
    }
}
