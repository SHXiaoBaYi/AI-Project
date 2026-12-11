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
 * 按「导单配置」多条规则的每日时刻触发：匹配群名关键字，
 * 采集上次生成成功到本次采集时刻之间全部 @ 机器人的订单，去重并套用修改后按模板出表发群。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderImportDailyCollectScheduler {

    private final OrderImportConfigService configService;
    private final OrderImportRobotHandler orderImportRobotHandler;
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
        int exported = 0;
        int empty = 0;
        int failed = 0;
        StringBuilder detail = new StringBuilder();
        boolean unify = rule.getUnifyChangeEnabled() != null && rule.getUnifyChangeEnabled() == 1;
        for (Map<String, Object> g : groups) {
            String cid = g.get("open_conversation_id") == null ? "" : String.valueOf(g.get("open_conversation_id"));
            String title = g.get("title") == null ? "" : String.valueOf(g.get("title"));
            if (!StringUtils.hasText(cid)) {
                continue;
            }
            if (!unify) {
                if (client != null) {
                    String text = "### 导单汇总窗口（" + time + "）\n\n"
                            + "规则：" + nullToEmpty(rule.getRuleName()) + "\n"
                            + "本群名含「" + keyword + "」，今日汇总时刻已到。\n\n"
                            + "本规则已关闭自动出表，仅提醒。需要出表请 @我 发送「生成发货单」"
                            + "（会主动拉取上次成功至今的群消息）。";
                    client.sendRobotGroupMarkdown(cid, "发货单提醒", text);
                }
                continue;
            }
            String result = orderImportRobotHandler.exportGroupWindow(cid);
            if (result != null && result.startsWith("窗口内无订单")) {
                empty++;
                if (client != null) {
                    client.sendRobotGroupMarkdown(cid, "发货单汇总",
                            "### 每日发货单汇总（" + time + "）\n\n窗口内未识别到新订单。");
                }
            } else if (result != null && result.startsWith("失败")) {
                failed++;
                detail.append(title).append('=').append(result).append(';');
            } else {
                exported++;
                if (client != null && StringUtils.hasText(result)) {
                    // 文件已在 export 内发送；再补一条简讯
                    client.sendRobotGroupMarkdown(cid, "发货单汇总",
                            "### 每日发货单汇总（" + time + "）\n\n已按模板发出最新发货单 / ERP 导入表，请以本轮附件为准。"
                                    + "核对发货单后可 @我 发送「已核对发货单」。");
                }
            }
        }
        String msg = "规则#" + rule.getId() + "「" + keyword + "@" + time + "」匹配群 "
                + groups.size() + "，出表 " + exported + "，空窗 " + empty + "，失败 " + failed
                + (detail.isEmpty() ? "" : ("；明细：" + detail));
        configService.markRuleRun(rule.getId(), msg);
        log.info("order-import rule collect done: {}", msg);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
