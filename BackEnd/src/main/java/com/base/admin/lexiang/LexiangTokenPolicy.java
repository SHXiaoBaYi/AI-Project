package com.base.admin.lexiang;

import java.time.LocalDateTime;

/**
 * 全站共用一张 access_token 时的换票判断。纯函数，方便单测。
 */
public final class LexiangTokenPolicy {

    public enum Decision {
        /** 缓存仍可用，直接返回 */
        USE,
        /** 可以打换票接口 */
        REFRESH,
        /** 票已失效，且本窗口换票次数已满 */
        REJECT
    }

    private LexiangTokenPolicy() {
    }

    public static Decision decide(LocalDateTime now,
                                  LocalDateTime expireAt,
                                  int refreshAheadSeconds,
                                  LocalDateTime windowStartedAt,
                                  int windowFetchCount,
                                  int rateLimit,
                                  int rateWindowSeconds) {
        boolean hasExpiry = expireAt != null;
        boolean expired = !hasExpiry || !now.isBefore(expireAt);
        int ahead = Math.max(refreshAheadSeconds, 0);
        boolean fresh = hasExpiry && expireAt.isAfter(now.plusSeconds(ahead));
        boolean limited = rateLimited(now, windowStartedAt, windowFetchCount, rateLimit, rateWindowSeconds);
        if (fresh) {
            return Decision.USE;
        }
        if (!expired && limited) {
            return Decision.USE;
        }
        if (limited) {
            return Decision.REJECT;
        }
        return Decision.REFRESH;
    }

    public static boolean rateLimited(LocalDateTime now,
                                      LocalDateTime windowStartedAt,
                                      int windowFetchCount,
                                      int rateLimit,
                                      int rateWindowSeconds) {
        if (rateLimit <= 0 || rateWindowSeconds <= 0 || windowStartedAt == null) {
            return false;
        }
        if (!now.isBefore(windowStartedAt.plusSeconds(rateWindowSeconds))) {
            return false;
        }
        return windowFetchCount >= rateLimit;
    }

    /** 窗口已过期时对外显示 0，避免把上一窗的次数当成当前窗。 */
    public static int effectiveFetchCount(LocalDateTime now,
                                          LocalDateTime windowStartedAt,
                                          int windowFetchCount,
                                          int rateWindowSeconds) {
        if (rateWindowSeconds <= 0 || windowStartedAt == null) {
            return 0;
        }
        if (!now.isBefore(windowStartedAt.plusSeconds(rateWindowSeconds))) {
            return 0;
        }
        return Math.max(windowFetchCount, 0);
    }

    public static Window nextWindow(LocalDateTime now,
                                    LocalDateTime windowStartedAt,
                                    int windowFetchCount,
                                    int rateWindowSeconds) {
        if (rateWindowSeconds <= 0 || windowStartedAt == null
                || !now.isBefore(windowStartedAt.plusSeconds(rateWindowSeconds))) {
            return new Window(now, 1);
        }
        return new Window(windowStartedAt, Math.max(windowFetchCount, 0) + 1);
    }

    public record Window(LocalDateTime startedAt, int fetchCount) {
    }
}
