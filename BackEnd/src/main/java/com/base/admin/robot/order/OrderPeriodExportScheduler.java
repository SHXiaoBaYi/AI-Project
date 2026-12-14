package com.base.admin.robot.order;

import com.base.admin.domain.vo.RobotOrderImportRuleVO;
import com.base.admin.domain.vo.RobotOrderTradePeriodVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * A/B 时段边界任务：
 * 1）发货单机器人：上一段单聊订单 → 推给对应员工；
 * 2）下单群：上一段收集订单 → 仅回群推送 ERP 导入文件（群内唯一主动回复；不推指定人）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderPeriodExportScheduler {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final OrderImportConfigService configService;
    private final OrderImportRobotHandler orderImportRobotHandler;
    private final OrderStructuredStoreService structuredStoreService;
    private final JdbcTemplate jdbc;

    private volatile String lastFireKey = "";

    @Scheduled(cron = "${robot.order-import.tick-cron:0 * * * * ?}",
            zone = "${robot.order-import.daily-zone:Asia/Shanghai}")
    public void tickPeriodEdges() {
        LocalDateTime now = LocalDateTime.now();
        String edge = matchPeriodEnd(now.toLocalTime());
        if (!StringUtils.hasText(edge)) {
            return;
        }
        String fireKey = now.toLocalDate() + "|" + edge;
        if (fireKey.equals(lastFireKey)) {
            return;
        }
        lastFireKey = fireKey;
        OrderShipPeriod.Range previous = OrderShipPeriod.previous(now, configService.listPeriods());
        String bizDate = previous.start().toLocalDate().format(DAY);
        String periodCode = previous.code();
        log.info("order period export fire edge={} period={} {} ~ {}",
                edge, periodCode, previous.start(), previous.endExclusive());
        runShipExports(previous, bizDate, periodCode);
        runGroupErpExports(bizDate, periodCode);
    }

    private void runShipExports(OrderShipPeriod.Range previous, String bizDate, String periodCode) {
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList("""
                    SELECT DISTINCT open_conversation_id, staff_id
                      FROM robot_order_inbox
                     WHERE is_active = 1
                       AND consumed = 0
                       AND create_time >= ?
                       AND create_time < ?
                       AND staff_id <> ''
                    """, java.sql.Timestamp.valueOf(previous.start()),
                    java.sql.Timestamp.valueOf(previous.endExclusive()));
        } catch (Exception ex) {
            log.warn("list ship period inbox failed: {}", ex.getMessage());
            return;
        }
        for (Map<String, Object> row : rows) {
            String cid = str(row.get("open_conversation_id"));
            String staffId = str(row.get("staff_id"));
            if (!StringUtils.hasText(cid) || !StringUtils.hasText(staffId)) {
                continue;
            }
            if (structuredStoreService.artifactAlreadySent("SHIP_SHEET", cid, staffId, bizDate, periodCode)) {
                continue;
            }
            try {
                String result = orderImportRobotHandler.exportPrivatePeriod(cid, staffId);
                boolean ok = result == null || !result.startsWith("失败");
                if (ok && result != null && result.startsWith("窗口内无订单")) {
                    continue;
                }
                structuredStoreService.saveArtifact("SHIP_SHEET", cid, staffId, bizDate, periodCode,
                        "发货单.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        new byte[0], staffId);
                structuredStoreService.markArtifactPushed("SHIP_SHEET", cid, staffId, bizDate, periodCode,
                        ok, ok ? "" : result);
            } catch (Exception ex) {
                log.warn("ship period export failed cid={}: {}", cid, ex.getMessage());
            }
        }
    }

    private void runGroupErpExports(String bizDate, String periodCode) {
        List<RobotOrderImportRuleVO> rules = configService.listRules();
        for (RobotOrderImportRuleVO rule : rules) {
            if (rule.getEnabled() == null || rule.getEnabled() != 1) {
                continue;
            }
            if (rule.getUnifyChangeEnabled() == null || rule.getUnifyChangeEnabled() != 1) {
                continue;
            }
            String keyword = rule.getGroupTitleKeyword();
            List<Map<String, Object>> groups = configService.listMatchedGroups(keyword);
            for (Map<String, Object> g : groups) {
                String cid = str(g.get("open_conversation_id"));
                if (!StringUtils.hasText(cid)) {
                    continue;
                }
                if (structuredStoreService.artifactAlreadySent("ERP_BOUTIQUE", cid, "", bizDate, periodCode)
                        || structuredStoreService.artifactAlreadySent("ERP_COLD", cid, "", bizDate, periodCode)) {
                    continue;
                }
                try {
                    String result = orderImportRobotHandler.exportGroupWindowSilent(cid);
                    boolean empty = result != null && result.startsWith("窗口内无订单");
                    boolean fail = result != null && result.startsWith("失败");
                    if (empty) {
                        continue;
                    }
                    structuredStoreService.saveArtifact("ERP_BOUTIQUE", cid, "", bizDate, periodCode,
                            "ERP-精品门店订单导入表格.xls", "application/vnd.ms-excel", new byte[0], cid);
                    structuredStoreService.markArtifactPushed("ERP_BOUTIQUE", cid, "", bizDate, periodCode,
                            !fail, fail ? result : "");
                    configService.markRuleRun(rule.getId(),
                            "period " + periodCode + " cid=" + cid + " result=" + nullToEmpty(result));
                } catch (Exception ex) {
                    log.warn("group erp period export failed cid={}: {}", cid, ex.getMessage());
                }
            }
        }
    }

    /** 当前分钟是否落在某时段的结束边界（14:00 / 20:00）。 */
    private String matchPeriodEnd(LocalTime now) {
        String hm = String.format("%02d:%02d", now.getHour(), now.getMinute());
        List<RobotOrderTradePeriodVO> periods = configService.listPeriods();
        if (periods == null || periods.isEmpty()) {
            periods = OrderTradeNoService.defaults();
        }
        for (RobotOrderTradePeriodVO p : periods) {
            if (p == null || p.getEnabled() == null || p.getEnabled() != 1) {
                continue;
            }
            String end = p.getEndTime() == null ? "" : p.getEndTime().trim();
            if (end.length() >= 5) {
                end = end.substring(0, 5);
            }
            if (hm.equals(end)) {
                return end;
            }
        }
        // B 跨天：结束在次日 14:00，上面已能命中 A 的 end；同时兼容默认
        if ("14:00".equals(hm) || "20:00".equals(hm)) {
            return hm;
        }
        return "";
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
