package com.flightpricemonitor.app.ui;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;

import com.flightpricemonitor.app.R;
import com.flightpricemonitor.app.crawl.WebViewFetcher;

import java.util.Arrays;
import java.util.List;

/** 平台登录：用 WebView 完成登录，Cookie 自动与后台抓取共用。 */
public class LoginActivity extends Activity {

    /** 可选登录以提升命中率（仅保留可用 OTA）。 */
    private static final String[] LABELS = {"携程", "飞猪", "同程", "去哪儿", "智行"};
    private static final String[] URLS = {
            "https://passport.ctrip.com/user/login",
            "https://login.taobao.com/member/login.jhtml",
            "https://m.ly.com/passport",
            "https://user.qunar.com/mobile/login.jsp",
            "https://m.suanya.com/passport"
    };

    private WebView webView;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_login);

        webView = findViewById(R.id.webview);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setUserAgentString(WebViewFetcher.MOBILE_UA);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        CookieManager.getInstance().setAcceptCookie(true);
        try {
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
        } catch (Throwable ignored) {
        }

        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());

        Spinner spinner = findViewById(R.id.spinner_platform);
        List<String> labels = Arrays.asList(LABELS);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                load(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        findViewById(R.id.btn_login_done).setOnClickListener(v -> {
            CookieManager.getInstance().flush();
            finish();
        });

        load(0);
    }

    private void load(int position) {
        if (position < 0 || position >= URLS.length) {
            return;
        }
        if (position == 0) {
            // 携程登录页只在桌面版渲染表单
            webView.getSettings().setUserAgentString(WebViewFetcher.DESKTOP_UA);
        } else {
            webView.getSettings().setUserAgentString(WebViewFetcher.MOBILE_UA);
        }
        webView.loadUrl(URLS[position]);
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.setWebChromeClient(null);
                webView.setWebViewClient(null);
                if (webView.getParent() instanceof android.view.ViewGroup) {
                    ((android.view.ViewGroup) webView.getParent()).removeView(webView);
                }
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
        }
        super.onDestroy();
    }
}
