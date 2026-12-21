package com.base.admin.service;

import com.base.admin.exception.BusinessException;
import com.base.admin.robot.order.OrderTesterDataPurgeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 钉钉 OpenAPI 调用看守。定时轮询一旦在短时间内反复打同一类接口，立刻停掉并通知王方扬。
 */
@Slf4j
@Service
public class DingTalkOpenApiGuard {

    static final long WINDOW_MS = 10 * 60_000L;
    static final int DOWNLOAD_LIMIT = 16;
    static final int FILE_LIMIT = 200;
    static final int SEND_LIMIT = 36;
    static final int TOKEN_LIMIT = 60;
    static final int OTHER_LIMIT = 80;
    static final int DIRECTORY_LIMIT = 800;
    static final int GLOBAL_LIMIT = 1000;

    private final ObjectProvider<DingTalkCalendarClient> dingTalkCalendarClient;
    private final JdbcTemplate jdbc;

    private final Map<String, ArrayDeque<Long>> hits = new ConcurrentHashMap<>();
    private final ArrayDeque<Long> globalHits = new ArrayDeque<>();
    private final ThreadLocal<Boolean> notifyBypass = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private volatile boolean tripped;
    private volatile boolean notified;
    private volatile String tripReason = "";

    public DingTalkOpenApiGuard(ObjectProvider<DingTalkCalendarClient> dingTalkCalendarClient, JdbcTemplate jdbc) {
        this.dingTalkCalendarClient = dingTalkCalendarClient;
        this.jdbc = jdbc;
    }

    public void beforeCall(String url) {
        if (!openApi(url) || Boolean.TRUE.equals(notifyBypass.get())) {
            return;
        }
        String key = normalize(url);
        long now = System.currentTimeMillis();
        int keyCount;
        int globalCount;
        synchronized (this) {
            if (tripped) {
                throw new BusinessException("钉钉接口调用过于频繁，已暂停，避免额度被打光");
            }
            keyCount = push(hits.computeIfAbsent(key, ignored -> new ArrayDeque<>()), now);
            globalCount = push(globalHits, now);
            String reason = tripReason(key, keyCount, globalCount);
            if (reason != null) {
                tripped = true;
                tripReason = reason;
            }
        }
        if (tripped) {
            notifyOnce();
            throw new BusinessException("钉钉接口调用过于频繁，已暂停，避免额度被打光");
        }
    }

    public boolean tripped() {
        return tripped;
    }

    public String tripReason() {
        return tripReason;
    }

    public void runNotifying(Runnable action) {
        notifyBypass.set(Boolean.TRUE);
        try {
            action.run();
        } finally {
            notifyBypass.remove();
        }
    }

    static boolean openApi(String url) {
        if (!StringUtils.hasText(url)) {
            return false;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains("sendbysession") || lower.contains("/robot/send?")) {
            return false;
        }
        return lower.contains("api.dingtalk.com") || lower.contains("oapi.dingtalk.com");
    }

    static String normalize(String url) {
        if (!StringUtils.hasText(url)) {
            return "";
        }
        String text = url.trim();
        int q = text.indexOf('?');
        if (q > 0) {
            text = text.substring(0, q);
        }
        text = text.replaceFirst("^https://api\\.dingtalk\\.com", "");
        text = text.replaceFirst("^https://oapi\\.dingtalk\\.com", "");
        return text.replaceAll("/spaces/[^/]+/", "/spaces/*/");
    }

    static boolean downloadApi(String key) {
        String lower = key == null ? "" : key.toLowerCase(Locale.ROOT);
        return lower.contains("downloadinfos");
    }

    static boolean fileApi(String key) {
        String lower = key == null ? "" : key.toLowerCase(Locale.ROOT);
        return lower.contains("dentries")
                || lower.contains("convfile")
                || lower.contains("/storage/")
                || lower.contains("/drive/");
    }

    static boolean sendApi(String key) {
        String lower = key == null ? "" : key.toLowerCase(Locale.ROOT);
        return lower.contains("groupmessages/send")
                || lower.contains("otomessages/batchsend")
                || lower.contains("media/upload")
                || lower.contains("messagefiles/download")
                || lower.contains("corpconversation/asyncsend");
    }

    static boolean tokenApi(String key) {
        String lower = key == null ? "" : key.toLowerCase(Locale.ROOT);
        return lower.contains("accesstoken") || lower.contains("gettoken");
    }

    static boolean directoryApi(String key) {
        String lower = key == null ? "" : key.toLowerCase(Locale.ROOT);
        return lower.contains("/user/list")
                || lower.contains("/department/listsub")
                || lower.contains("/user/get")
                || lower.contains("getbyunionid")
                || lower.contains("getbymobile")
                || lower.contains("get_by_mobile");
    }

    static int limitOf(String key) {
        if (downloadApi(key)) {
            return DOWNLOAD_LIMIT;
        }
        if (fileApi(key)) {
            return FILE_LIMIT;
        }
        if (sendApi(key)) {
            return SEND_LIMIT;
        }
        if (tokenApi(key)) {
            return TOKEN_LIMIT;
        }
        if (directoryApi(key)) {
            return DIRECTORY_LIMIT;
        }
        return OTHER_LIMIT;
    }

    static String tripReason(String key, int keyCount, int globalCount) {
        if (keyCount > limitOf(key)) {
            return "接口 " + key + " 在 10 分钟内调用 " + keyCount + " 次";
        }
        if (globalCount > GLOBAL_LIMIT) {
            return "钉钉 OpenAPI 在 10 分钟内合计调用 " + globalCount + " 次";
        }
        return null;
    }

    private static int push(ArrayDeque<Long> queue, long now) {
        queue.addLast(now);
        while (!queue.isEmpty() && now - queue.peekFirst() > WINDOW_MS) {
            queue.removeFirst();
        }
        return queue.size();
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    public void retryNotify() {
        if (tripped && !notified) {
            notifyOnce();
        }
    }

    private synchronized void notifyOnce() {
        if (notified) {
            return;
        }
        String reason = StringUtils.hasText(tripReason) ? tripReason : "短时间内调用次数异常";
        String body = "钉钉 OpenAPI 出现异常高频调用，已暂停继续调用，避免额度被打光。"
                + reason + "。请检查定时任务是否在空转。";
        log.error("dingtalk openapi loop tripped: {}", reason);
        final boolean[] ok = {false};
        runNotifying(() -> ok[0] = sendToWangFangyang(body));
        if (ok[0]) {
            notified = true;
        }
    }

    private boolean sendToWangFangyang(String body) {
        List<String> staffIds = testerStaffIds();
        if (staffIds.isEmpty()) {
            log.warn("dingtalk openapi loop, no dingTalk staff for 王方扬");
            return false;
        }
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (client == null) {
            log.warn("dingtalk openapi loop, dingtalk client missing");
            return false;
        }
        boolean any = false;
        for (String staffId : staffIds) {
            DingTalkCalendarClient.NoticeCall call = client.sendRobotPrivateText(staffId, body);
            if (call != null && call.success()) {
                log.info("dingtalk openapi loop notified staff={}", staffId);
                any = true;
            } else {
                log.warn("dingtalk openapi loop notify failed staff={} msg={}",
                        staffId, call == null ? "" : call.message());
            }
        }
        return any;
    }

    private List<String> testerStaffIds() {
        try {
            return jdbc.query("""
                    SELECT DISTINCT d.dingtalk_user_id
                      FROM hr_user_dingtalk d
                      INNER JOIN sys_user u ON u.user_id = d.user_id
                     WHERE d.is_active = 1
                       AND d.dingtalk_user_id IS NOT NULL
                       AND d.dingtalk_user_id <> ''
                       AND (u.nickname = ? OR u.username = ?)
                    """, (rs, i) -> rs.getString(1),
                    OrderTesterDataPurgeService.TESTER_NAME, OrderTesterDataPurgeService.TESTER_NAME);
        } catch (Exception ex) {
            log.warn("load 王方扬 staff failed: {}", ex.getMessage());
            return List.of();
        }
    }
}
