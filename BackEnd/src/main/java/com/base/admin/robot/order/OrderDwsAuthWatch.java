package com.base.admin.robot.order;

import com.base.admin.service.DingTalkCalendarClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 生产机钉钉登录失效时，马上单聊通知王方扬。他在手机钉钉回复「登录状态」可以再查一次。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderDwsAuthWatch {

    private final OrderDwsAuthService authService;
    private final OrderDwsDeviceLogin deviceLogin;
    private final OrderGroupRecallWatch recallWatch;
    private final OrderGroupProfileSync profileSync;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<DingTalkCalendarClient> dingTalkCalendarClient;

    private volatile boolean failureNotified;
    private volatile String notifiedUrl = "";

    @Scheduled(fixedDelay = 60_000, initialDelay = 15_000)
    public void reconcile() {
        OrderDwsAuthService.Status status = authService.check();
        if (status.authenticated()) {
            if (failureNotified) {
                log.info("dws login recovered");
            }
            failureNotified = false;
            notifiedUrl = "";
            deviceLogin.clearIfDone();
            profileSync.ensureKnownGroups();
            return;
        }
        OrderDwsDeviceLogin.Prompt prompt = deviceLogin.ensurePrompt();
        if (failureNotified && prompt.url().equals(notifiedUrl)) {
            return;
        }
        if (notifyFailure(status, prompt)) {
            failureNotified = true;
            notifiedUrl = prompt.url();
        }
    }

    public boolean asksStatus(String text) {
        return OrderDwsAuthService.asksStatus(text);
    }

    public boolean isWangFangyang(String staffId, String nick) {
        if (StringUtils.hasText(nick) && OrderTesterDataPurgeService.TESTER_NAME.equals(nick.trim())) {
            return true;
        }
        if (!StringUtils.hasText(staffId)) {
            return false;
        }
        try {
            Integer n = jdbc.queryForObject("""
                    SELECT COUNT(1)
                      FROM hr_user_dingtalk d
                      INNER JOIN sys_user u ON u.user_id = d.user_id
                     WHERE d.is_active = 1
                       AND d.dingtalk_user_id = ?
                       AND (u.nickname = ? OR u.username = ?)
                    """, Integer.class, staffId.trim(),
                    OrderTesterDataPurgeService.TESTER_NAME, OrderTesterDataPurgeService.TESTER_NAME);
            return n != null && n > 0;
        } catch (Exception ex) {
            log.warn("check wangfangyang staff failed: {}", ex.getMessage());
            return false;
        }
    }

    public String statusReply() {
        OrderDwsAuthService.Status status = authService.check();
        StringBuilder text = new StringBuilder();
        if (status.authenticated()) {
            text.append("生产机钉钉登录：有效\n");
        } else {
            text.append("生产机钉钉登录：失效\n");
            String reason = OrderDwsAuthService.safeReason(status.reason());
            if (StringUtils.hasText(reason)) {
                text.append("原因：").append(reason).append('\n');
            }
            OrderDwsDeviceLogin.Prompt prompt = deviceLogin.ensurePrompt();
            if (StringUtils.hasText(prompt.code())) {
                text.append("授权码：").append(prompt.code()).append('\n');
            }
            if (StringUtils.hasText(prompt.url())) {
                text.append("重新授权：").append(prompt.url()).append('\n');
            }
        }
        for (String title : OrderKnownGroups.TITLES) {
            text.append(title).append("：").append(recallWatch.watchState(title, status.authenticated())).append('\n');
        }
        return text.toString().trim();
    }

    private boolean notifyFailure(OrderDwsAuthService.Status status, OrderDwsDeviceLogin.Prompt prompt) {
        List<String> staffIds = testerStaffIds();
        if (staffIds.isEmpty()) {
            log.warn("dws login failed, no dingTalk staff for 王方扬");
            return false;
        }
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (client == null) {
            log.warn("dws login failed, dingtalk client missing");
            return false;
        }
        String reason = OrderDwsAuthService.safeReason(status.reason());
        StringBuilder body = new StringBuilder("生产机钉钉登录已失效，三个下单群的消息撤回订阅停了。");
        if (StringUtils.hasText(reason)) {
            body.append("原因：").append(reason).append("。");
        }
        if (prompt != null && StringUtils.hasText(prompt.code())) {
            body.append("授权码：").append(prompt.code()).append("。");
        }
        if (prompt != null && StringUtils.hasText(prompt.url())) {
            body.append("请用手机钉钉打开重新授权：").append(prompt.url());
        } else {
            body.append("重新授权地址还没生成，请回复「登录状态」再取一次。");
        }
        boolean sent = false;
        for (String staffId : staffIds) {
            DingTalkCalendarClient.NoticeCall call = client.sendRobotPrivateText(staffId, body.toString());
            if (call != null && call.success()) {
                sent = true;
                log.info("dws login failure notified staff={}", staffId);
            } else {
                log.warn("dws login failure notify failed staff={} msg={}",
                        staffId, call == null ? "" : call.message());
            }
        }
        return sent;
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
