package com.base.admin.robot.order;

import com.base.admin.domain.vo.RobotOrderImportRuleVO;
import com.base.admin.robot.RobotCallContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * A/B 时段边界任务：
 * 1）发货单机器人：上一段<strong>单聊</strong>订单 → 推给对应员工；
 * 2）下单群：按该规则自己的时间段，上一段到点后回群推送下载ERP、报单、审单。
 * <p>
 * 用 DB 水位认领 fire_key，错过整点分钟后在本段内仍可补跑；发文件失败不标 SENT，可重试。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderPeriodExportScheduler {

    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter FIRE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    private final OrderImportConfigService configService;
    private final OrderImportRobotHandler orderImportRobotHandler;
    private final OrderStructuredStoreService structuredStoreService;
    private final OrderShipRobotService orderShipRobotService;
    private final JdbcTemplate jdbc;

    @Scheduled(cron = "${robot.order-import.tick-cron:0 * * * * ?}",
            zone = "${robot.order-import.daily-zone:Asia/Shanghai}")
    public void tickPeriodEdges() {
        LocalDateTime now = LocalDateTime.now(ZONE);
        List<RobotOrderImportRuleVO> rules = configService.listRules();
        Long shipRuleId = null;
        for (RobotOrderImportRuleVO rule : rules) {
            if (rule.getEnabled() == null || rule.getEnabled() != 1 || rule.getId() == null) {
                continue;
            }
            if (shipRuleId == null) {
                shipRuleId = rule.getId();
            }
            if (rule.getUnifyChangeEnabled() == null || rule.getUnifyChangeEnabled() != 1) {
                continue;
            }
            fireGroupRule(now, rule);
        }
        if (shipRuleId != null) {
            fireShip(now, configService.listPeriods(shipRuleId));
        }
    }

    private void fireGroupRule(LocalDateTime now, RobotOrderImportRuleVO rule) {
        OrderShipPeriod.Range previous = OrderShipPeriod.previous(now, configService.listPeriods(rule.getId()));
        if (now.isBefore(previous.endExclusive())) {
            return;
        }
        fireGroupAddon(now, rule, previous);
        String fireKey = "R" + rule.getId() + "|" + FIRE.format(previous.endExclusive());
        if (!tryClaimFire(fireKey, previous)) {
            runGroupErpExports(rule);
            return;
        }
        log.info("order period export fire key={} rule={} period={} {} ~ {}",
                fireKey, rule.getId(), previous.code(), previous.start(), previous.endExclusive());
        runGroupErpExports(rule);
    }

    private void fireShip(LocalDateTime now, List<com.base.admin.domain.vo.RobotOrderTradePeriodVO> periods) {
        OrderShipPeriod.Range previous = OrderShipPeriod.previous(now, periods);
        if (now.isBefore(previous.endExclusive())) {
            return;
        }
        String fireKey = "SHIP|" + FIRE.format(previous.endExclusive());
        String bizDate = previous.start().toLocalDate().format(DAY);
        String periodCode = previous.code();
        if (!tryClaimFire(fireKey, previous)) {
            runShipExports(previous, bizDate, periodCode);
            return;
        }
        runShipExports(previous, bizDate, periodCode);
    }

    /**
     * INSERT 认领；已存在则返回 false。
     */
    private boolean tryClaimFire(String fireKey, OrderShipPeriod.Range previous) {
        try {
            int n = jdbc.update("""
                    INSERT IGNORE INTO robot_order_period_fire
                      (fire_key, biz_date, period_code, fired_at)
                    VALUES (?, ?, ?, NOW())
                    """, fireKey,
                    previous.start().toLocalDate().format(DAY),
                    previous.code());
            return n > 0;
        } catch (Exception ex) {
            log.warn("claim period fire failed key={}: {}", fireKey, ex.getMessage());
            // 表未就绪时退回内存不可靠；宁可本分钟再试
            return false;
        }
    }

    private void runShipExports(OrderShipPeriod.Range previous, String bizDate, String periodCode) {
        List<Map<String, Object>> rows;
        try {
            // 排除已建档下单群：群订单只走 ERP 回群，不进发货单私聊推送
            rows = jdbc.queryForList("""
                    SELECT DISTINCT i.open_conversation_id, i.staff_id
                      FROM robot_order_inbox i
                     WHERE i.is_active = 1
                       AND i.consumed = 0
                       AND i.create_time >= ?
                       AND i.create_time < ?
                       AND i.staff_id <> ''
                       AND NOT EXISTS (
                           SELECT 1 FROM robot_group_profile g
                            WHERE g.open_conversation_id = i.open_conversation_id
                              AND g.is_active = 1
                       )
                    """, java.sql.Timestamp.valueOf(previous.start()),
                    java.sql.Timestamp.valueOf(previous.endExclusive()));
        } catch (Exception ex) {
            log.warn("list ship period inbox failed: {}", ex.getMessage());
            return;
        }
        String shipCode = orderShipRobotService.robotCode();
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
                RobotCallContext.set(shipCode);
                String result = orderImportRobotHandler.exportPrivatePeriod(cid, staffId);
                if (isEmptyWindow(result)) {
                    // 上一段无单：记完成，避免每分钟重算
                    structuredStoreService.saveArtifact("SHIP_SHEET", cid, staffId, bizDate, periodCode,
                            "发货单.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                            new byte[0], staffId);
                    structuredStoreService.markArtifactPushed("SHIP_SHEET", cid, staffId, bizDate, periodCode,
                            true, "empty");
                    continue;
                }
                boolean ok = isExportSuccess(result);
                structuredStoreService.saveArtifact("SHIP_SHEET", cid, staffId, bizDate, periodCode,
                        "发货单.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        new byte[0], staffId);
                structuredStoreService.markArtifactPushed("SHIP_SHEET", cid, staffId, bizDate, periodCode,
                        ok, ok ? "" : nullToEmpty(result));
            } catch (Exception ex) {
                log.warn("ship period export failed cid={}: {}", cid, ex.getMessage());
            } finally {
                RobotCallContext.clear();
            }
        }
    }

    private void runGroupErpExports(RobotOrderImportRuleVO rule) {
        String keyword = rule.getGroupTitleKeyword();
        List<Map<String, Object>> groups = configService.listMatchedGroups(keyword);
        for (Map<String, Object> g : groups) {
            String cid = str(g.get("open_conversation_id"));
            if (!StringUtils.hasText(cid)) {
                continue;
            }
            if (!rule.getId().equals(configService.matchRuleId(cid))) {
                continue;
            }
            OrderInboxService.PeriodLoad period = orderImportServicePeriod(cid);
            if (period == null || period.range() == null) {
                continue;
            }
            String bizDate = period.range().start().toLocalDate().format(DAY);
            String periodCode = period.range().code();
            if (structuredStoreService.artifactAlreadySent("ERP_PERIOD_PUSH", cid, "", bizDate, periodCode)) {
                continue;
            }
            try {
                String result = orderImportRobotHandler.exportGroupWindowSilent(cid);
                if (isEmptyWindow(result)) {
                    structuredStoreService.saveArtifact("ERP_PERIOD_PUSH", cid, "", bizDate, periodCode,
                            "ERP-period-push.marker", "text/plain", new byte[0], cid);
                    structuredStoreService.markArtifactPushed("ERP_PERIOD_PUSH", cid, "", bizDate, periodCode,
                            true, "empty");
                    continue;
                }
                boolean ok = isExportSuccess(result);
                structuredStoreService.saveArtifact("ERP_PERIOD_PUSH", cid, "", bizDate, periodCode,
                        "ERP-period-push.marker", "text/plain", new byte[0], cid);
                structuredStoreService.markArtifactPushed("ERP_PERIOD_PUSH", cid, "", bizDate, periodCode,
                        ok, ok ? "" : nullToEmpty(result));
                configService.markRuleRun(rule.getId(),
                        "period " + periodCode + " cid=" + cid + " result=" + nullToEmpty(result));
            } catch (Exception ex) {
                log.warn("group erp period export failed cid={}: {}", cid, ex.getMessage());
            }
        }
    }

    /** 时段结束后 1 小时，把这一段的加单回群推送下载ERP、报单、审单。没有加单不发消息。 */
    private void fireGroupAddon(LocalDateTime now, RobotOrderImportRuleVO rule, OrderShipPeriod.Range previous) {
        if (previous == null || now.isBefore(previous.endExclusive().plusHours(OrderAddonIntent.GRACE_HOURS))) {
            return;
        }
        String keyword = rule.getGroupTitleKeyword();
        List<Map<String, Object>> groups = configService.listMatchedGroups(keyword);
        String bizDate = previous.start().toLocalDate().format(DAY);
        String periodCode = previous.code() + "加单";
        for (Map<String, Object> g : groups) {
            String cid = str(g.get("open_conversation_id"));
            if (!StringUtils.hasText(cid) || !rule.getId().equals(configService.matchRuleId(cid))) {
                continue;
            }
            if (structuredStoreService.artifactAlreadySent("ERP_ADDON_PUSH", cid, "", bizDate, periodCode)) {
                continue;
            }
            try {
                String result = orderImportRobotHandler.exportAddon(cid, previous);
                if (result != null && result.startsWith("失败")) {
                    log.warn("addon period export failed cid={}: {}", cid, result);
                    continue;
                }
                structuredStoreService.saveArtifact("ERP_ADDON_PUSH", cid, "", bizDate, periodCode,
                        "ERP-addon-push.marker", "text/plain", new byte[0], cid);
                structuredStoreService.markArtifactPushed("ERP_ADDON_PUSH", cid, "", bizDate, periodCode,
                        true, isEmptyWindow(result) ? "empty" : "");
            } catch (Exception ex) {
                log.warn("addon period export failed cid={}: {}", cid, ex.getMessage());
            }
        }
    }

    private OrderInboxService.PeriodLoad orderImportServicePeriod(String cid) {
        return orderImportRobotHandler.previousPeriod(cid);
    }

    static boolean isEmptyWindow(String result) {
        return result != null && (result.startsWith("窗口内无订单") || result.startsWith("窗口内无加单"));
    }

    static boolean isExportSuccess(String result) {
        if (result == null) {
            return true;
        }
        if (result.startsWith("失败")) {
            return false;
        }
        return !result.contains("文件发送失败");
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
