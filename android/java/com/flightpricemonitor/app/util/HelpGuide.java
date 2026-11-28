package com.flightpricemonitor.app.util;

/** 常见失败原因 → 用户可操作的解决说明。 */
public final class HelpGuide {

    private HelpGuide() {
    }

    /** 根据状态/日志文本给出解决建议（不附带联系方式）。 */
    public static String tipFor(String blob) {
        String s = blob == null ? "" : blob;
        if (containsAny(s, "悬浮窗", "显示在其他应用上层")) {
            return "1. 打开「我 → 授权悬浮窗」\n"
                    + "2. 开启「允许显示在其他应用上层」\n"
                    + "3. 返回后重新点「立即抓取」";
        }
        if (containsAny(s, "还没有监控航线", "还没有航线", "未配置航线")) {
            return "1. 打开底部「航班设置」\n"
                    + "2. 点「＋ 添加航线」或「修改航线」\n"
                    + "3. 选好城市与日期后保存，再回来点「立即抓取」";
        }
        if (containsAny(s, "未勾选", "比价平台", "抓取平台", "至少一个平台", "没有启用平台")) {
            return "1. 打开「航班设置 → 比价平台」\n"
                    + "2. 至少勾选一个平台（如携程 / 飞猪）\n"
                    + "3. 返回监控页再点「立即抓取」";
        }
        if (containsAny(s, "要求登录", "需要登录", "登录平台")) {
            return "1. 打开「我 → 登录平台」\n"
                    + "2. 选择对应平台并完成网页登录\n"
                    + "3. 点「完成」返回后再点「立即抓取」";
        }
        if (containsAny(s, "访问过于频繁", "访问受限", "暂时无法获取", "稍后重试", "被拦截",
                "whaleguard")) {
            return "1. 先等待 30～60 分钟再试，不要连续多次点「立即抓取」\n"
                    + "2. 「航班设置」里监控间隔保持 ≥ 30 分钟\n"
                    + "3. 可暂时少勾选几个平台后再试\n"
                    + "4. 需要登录的平台先在「我 → 登录平台」登录";
        }
        if (containsAny(s, "SendKey", "微信推送", "微信提醒", "Server酱", "serverchan")) {
            return "1. 微信关注「Server酱」公众号，登录 sct.ftqq.com 复制 SendKey\n"
                    + "2. 回到「我 → 微信提醒」粘贴 SendKey，点「保存绑定」\n"
                    + "3. 点「发送测试」确认微信能收到消息\n"
                    + "4. 免费版每天 5 条；会员每天最多 1000 条（以官网为准）";
        }
        if (containsAny(s, "网页组件", "WebView", "初始化失败", "网络", "timeout", "超时", "UnknownHost")) {
            return "1. 确认手机网络正常（可开关飞行模式重试）\n"
                    + "2. 若开了 VPN / 代理，先关掉再试\n"
                    + "3. 强行停止 App 后重新打开再试";
        }
        if (containsAny(s, "未找到符合条件", "未拿到报价", "未解析到价格", "页面没有返回",
                "没有拿到", "无有效价格")) {
            return "1. 换一个日期或航线再试\n"
                    + "2. 到「我 → 登录平台」登录对应平台后重试\n"
                    + "3. 间隔一段时间后再点「立即抓取」\n"
                    + "4. 可减少同时勾选的平台数量";
        }
        if (containsAny(s, "完成 0/0", "失败 1", "查询异常", "抓取异常", "服务未就绪")) {
            return "1. 先确认「我」页已开启悬浮窗权限\n"
                    + "2. 「航班设置」里已有航线且勾选了平台\n"
                    + "3. 点状态条查看各平台的具体失败原因";
        }
        return "可稍后重试；请检查航线、平台勾选与悬浮窗权限。";
    }

    public static boolean needsOverlay(String blob) {
        return containsAny(blob, "悬浮窗", "显示在其他应用上层");
    }

    public static boolean needsLogin(String blob) {
        return containsAny(blob, "要求登录", "需要登录", "登录平台");
    }

    public static boolean needsRoute(String blob) {
        return containsAny(blob, "还没有监控航线", "还没有航线", "未配置航线");
    }

    public static boolean needsPlatform(String blob) {
        return containsAny(blob, "未勾选", "比价平台", "抓取平台", "至少一个平台", "没有启用平台");
    }

    private static boolean containsAny(String s, String... keys) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (String k : keys) {
            if (s.contains(k)) {
                return true;
            }
        }
        return false;
    }
}
