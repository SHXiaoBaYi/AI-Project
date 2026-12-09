package com.base.admin.robot.order;

import com.base.admin.domain.vo.RobotOrderImportRuleVO;
import com.base.admin.service.DingTalkCalendarClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalTime;
import java.util.List;
import java.util.Map;

/**
 * 按「导单配置」多条规则的每日时刻触发：匹配群名关键字并下发统一变更窗口提醒。
 * 群聊全量拉取与变更合并出表在后续对接钉钉会话读能力后补齐。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderImportDailyCollectScheduler {

    private final OrderImportConfigService configService;
    private final ObjectProvider<DingTalkCalendarClient> dingTalkCalendarClient;

    /** 每分钟检查是否有规则到点（支持多条、不同时刻）。 */
    @Scheduled(cron = "${robot.order-import.tick-cron:0 * * * * ?}",
            zone = "${robot.order-import.daily-zone:Asia/Shanghai}")
    public void tickDueRules() {
        List<RobotOrderImportRuleVO> due = configService.listDueRules(LocalTime.now());
        if (due.isEmpty()) {
            return;
        }
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        for (RobotOrderImportRuleVO rule : due) {
            runOne(rule, client);
        }
    }

    private void runOne(RobotOrderImportRuleVO rule, DingTalkCalendarClient client) {
        String keyword = rule.getGroupTitleKeyword();
        String time = rule.getCollectTime();
        List<Map<String, Object>> groups = configService.listMatchedGroups(keyword);
        if (groups.isEmpty()) {
            String msg = "规则#" + rule.getId() + "「" + keyword + "@" + time + "」未匹配到已建档群";
            configService.markRuleRun(rule.getId(), msg);
            log.info("order-import rule collect: {}", msg);
            return;
        }
        int notified = 0;
        StringBuilder detail = new StringBuilder();
        boolean unify = rule.getUnifyChangeEnabled() != null && rule.getUnifyChangeEnabled() == 1;
        for (Map<String, Object> g : groups) {
            String cid = g.get("open_conversation_id") == null ? "" : String.valueOf(g.get("open_conversation_id"));
            String title = g.get("title") == null ? "" : String.valueOf(g.get("title"));
            if (!StringUtils.hasText(cid) || client == null) {
                continue;
            }
            String text = "### 导单统一变更窗口（" + time + "）\n\n"
                    + "规则：" + nullToEmpty(rule.getRuleName()) + "\n"
                    + "本群名含「" + keyword + "」，今日汇总窗口已到。\n\n"
                    + (unify
                    ? "若今日有已记录导单的后续变更，将统一合并后重新发出最新发货单 / 核对汇总 / ERP 导入表，请以本轮最新附件为准。\n\n"
                    : "本规则已关闭统一变更出表，仅提醒窗口到点。\n\n")
                    + "即时导单仍可 @我 并发送「导单」或标准订单文本。";
            var send = client.sendRobotGroupMarkdown(cid, "导单统一变更", text);
            if (send.success()) {
                notified++;
            } else {
                detail.append(title).append('=').append(send.message()).append(';');
            }
        }
        String msg = "规则#" + rule.getId() + "「" + keyword + "@" + time + "」匹配群 "
                + groups.size() + "，已通知 " + notified
                + (detail.isEmpty() ? "" : ("；失败：" + detail));
        configService.markRuleRun(rule.getId(), msg);
        log.info("order-import rule collect done: {}", msg);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
