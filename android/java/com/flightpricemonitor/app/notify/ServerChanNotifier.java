package com.flightpricemonitor.app.notify;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/** Server 酱 Turbo 推送。 */
public final class ServerChanNotifier {

    /** 总开关：true 时「我 → 微信提醒」可绑定 Server酱 SendKey 并推送。 */
    public static final boolean ENABLED = true;

    private ServerChanNotifier() {
    }

    public static boolean send(String key, String title, String desp) {
        if (!ENABLED) {
            return false;
        }
        if (key == null || key.trim().isEmpty()) {
            return false;
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL("https://sctapi.ftqq.com/" + key.trim() + ".send");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            String form = "title=" + URLEncoder.encode(cut(title, 60), "UTF-8")
                    + "&desp=" + URLEncoder.encode(cut(desp, 32000), "UTF-8");
            OutputStream os = conn.getOutputStream();
            os.write(form.getBytes("UTF-8"));
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = read(is);
            JSONObject obj = new JSONObject(body);
            return obj.optInt("code", -1) == 0;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String cut(String s, int max) {
        String v = s == null ? "" : s;
        return v.length() > max ? v.substring(0, max) : v;
    }

    private static String read(InputStream is) throws Exception {
        if (is == null) {
            return "";
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        is.close();
        return new String(out.toByteArray(), "UTF-8");
    }
}
