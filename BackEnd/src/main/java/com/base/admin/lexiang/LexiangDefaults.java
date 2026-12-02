package com.base.admin.lexiang;

/**
 * 乐享换票接口的固定约定。来源：获取 access_token（client_credentials）。
 */
public final class LexiangDefaults {

    public static final String TOKEN_URL = "https://lxapi.lexiangla.com/cgi-bin/token";
    public static final String CONTENT_TYPE = "application/json; charset=utf-8";
    public static final String GRANT_TYPE = "client_credentials";
    /** 到期前提前换票，避免临界时刻并发请求用到即将失效的票。 */
    public static final int REFRESH_AHEAD_SECONDS = 300;
    /** 换票接口频率：20 次 / 10 分钟。 */
    public static final int RATE_LIMIT = 20;
    public static final int RATE_WINDOW_SECONDS = 600;
    /** 文档示例有效期，响应缺 expires_in 时用。 */
    public static final int EXPIRES_IN_FALLBACK = 7200;

    private LexiangDefaults() {
    }
}
