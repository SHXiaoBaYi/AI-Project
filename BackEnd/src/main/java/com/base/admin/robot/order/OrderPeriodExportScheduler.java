package com.base.admin.robot.order;

import com.base.admin.domain.vo.RobotOrderImportRuleVO;
import com.base.admin.service.DingTalkOpenApiGuard;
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
import java.util.concurrent.ConcurrentHashMap;

/**
 * A/B 时段边界任务：下单群按该规则自己的时间段，上一段到点后回群推送下载ERP、报单、审单。
 * 发货单机器人不再按这两个固定时段自动汇总，需要时在单聊发「生成发货单」。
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
    static final long FAIL_COOL_MS = 15 * 60_000L;

    private final OrderImportConfigService configService;
    private final OrderImportRobotHandler orderImportRobotHandler;
    private final OrderStructuredStoreService structuredStoreService;
    private final JdbcTemplate jdbc;
    private final OrderCollectGate collectGate;
    private final DingTalkOpenApiGuard openApiGuard;

    private final Map<String, Long> retryAfter = new ConcurrentHashMap<>();

    @Scheduled(cron = "${robot.order-import.tick-cron:0 * * * * ?}",
            zone = "${robot.order-import.daily-zone:Asia/Shanghai}")
    public void tickPeriodEdges() {
        if (openApiGuard != null && openApiGuard.tripped()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(ZONE);
        List<RobotOrderImportRuleVO> rules = configService.listRules();
        for (RobotOrderImportRuleVO rule : rules) {
            if (rule.getEnabled() == null || rule.getEnabled() != 1 || rule.getId() == null) {
                continue;
            }
            if (rule.getUnifyChangeEnabled() == null || rule.getUnifyChangeEnabled() != 1) {
                continue;
            }
            fireGroupRule(now, rule);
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
            runGroupErpExports(rule, previous);
            return;
        }
        log.info("order period export fire key={} rule={} period={} {} ~ {}",
                fireKey, rule.getId(), previous.code(), previous.start(), previous.endExclusive());
        runGroupErpExports(rule, previous);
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
                    OrderShipPeriod.tradeDate(previous).format(DAY),
                    previous.code());
            return n > 0;
        } catch (Exception ex) {
            log.warn("claim period fire failed key={}: {}", fireKey, ex.getMessage());
            // 表未就绪时退回内存不可靠；宁可本分钟再试
            return false;
        }
    }

    private void runGroupErpExports(RobotOrderImportRuleVO rule, OrderShipPeriod.Range previous) {
        if (previous == null) {
            return;
        }
        String keyword = rule.getGroupTitleKeyword();
        List<Map<String, Object>> groups = configService.listMatchedGroups(keyword);
        String bizDate = OrderShipPeriod.tradeDate(previous).format(DAY);
        String periodCode = previous.code();
        for (Map<String, Object> g : groups) {
            String cid = str(g.get("open_conversation_id"));
            if (!StringUtils.hasText(cid)) {
                continue;
            }
            if (!rule.getId().equals(configService.matchRuleId(cid))) {
                continue;
            }
            // 已推送则跳过。时段起止用规则窗口计算，巡检不再读群文件。
            if (structuredStoreService.artifactAlreadySent("ERP_PERIOD_PUSH", cid, "", bizDate, periodCode)) {
                continue;
            }
            String coolKey = "ERP_PERIOD_PUSH|" + cid + "|" + bizDate + "|" + periodCode;
            if (cooling(coolKey)) {
                continue;
            }
            try {
                collectGate.await(cid);
                String result = orderImportRobotHandler.exportGroupWindowSilent(cid);
                if (isEmptyWindow(result)) {
                    structuredStoreService.saveArtifact("ERP_PERIOD_PUSH", cid, "", bizDate, periodCode,
                            "ERP-period-push.marker", "text/plain", new byte[0], cid);
                    structuredStoreService.markArtifactPushed("ERP_PERIOD_PUSH", cid, "", bizDate, periodCode,
                            true, "empty");
                    retryAfter.remove(coolKey);
                    continue;
                }
                boolean ok = isExportSuccess(result);
                structuredStoreService.saveArtifact("ERP_PERIOD_PUSH", cid, "", bizDate, periodCode,
                        "ERP-period-push.marker", "text/plain", new byte[0], cid);
                structuredStoreService.markArtifactPushed("ERP_PERIOD_PUSH", cid, "", bizDate, periodCode,
                        ok, ok ? "" : nullToEmpty(result));
                if (ok) {
                    retryAfter.remove(coolKey);
                } else {
                    rememberFail(coolKey);
                }
                configService.markRuleRun(rule.getId(),
                        "period " + periodCode + " cid=" + cid + " result=" + nullToEmpty(result));
            } catch (Exception ex) {
                log.warn("group erp period export failed cid={}: {}", cid, ex.getMessage());
                rememberFail(coolKey);
            }
        }
    }

    /** 时段结束后 1 小时先推一次上一段加单。当前时段后写的加单，由下一次加单完毕接着出。没有加单不发消息。 */
    private void fireGroupAddon(LocalDateTime now, RobotOrderImportRuleVO rule, OrderShipPeriod.Range previous) {
        if (previous == null || now.isBefore(previous.endExclusive().plusHours(OrderAddonIntent.GRACE_HOURS))) {
            return;
        }
        String keyword = rule.getGroupTitleKeyword();
        List<Map<String, Object>> groups = configService.listMatchedGroups(keyword);
        String bizDate = OrderShipPeriod.tradeDate(previous).format(DAY);
        String periodCode = previous.code() + "加单";
        for (Map<String, Object> g : groups) {
            String cid = str(g.get("open_conversation_id"));
            if (!StringUtils.hasText(cid) || !rule.getId().equals(configService.matchRuleId(cid))) {
                continue;
            }
            if (structuredStoreService.artifactAlreadySent("ERP_ADDON_PUSH", cid, "", bizDate, periodCode)) {
                continue;
            }
            String coolKey = "ERP_ADDON_PUSH|" + cid + "|" + bizDate + "|" + periodCode;
            if (cooling(coolKey)) {
                continue;
            }
            try {
                collectGate.await(cid);
                String result = orderImportRobotHandler.exportAddon(cid, previous);
                if (result != null && result.startsWith("失败")) {
                    log.warn("addon period export failed cid={}: {}", cid, result);
                    structuredStoreService.saveArtifact("ERP_ADDON_PUSH", cid, "", bizDate, periodCode,
                            "ERP-addon-push.marker", "text/plain", new byte[0], cid);
                    structuredStoreService.markArtifactPushed("ERP_ADDON_PUSH", cid, "", bizDate, periodCode,
                            false, result);
                    rememberFail(coolKey);
                    continue;
                }
                structuredStoreService.saveArtifact("ERP_ADDON_PUSH", cid, "", bizDate, periodCode,
                        "ERP-addon-push.marker", "text/plain", new byte[0], cid);
                structuredStoreService.markArtifactPushed("ERP_ADDON_PUSH", cid, "", bizDate, periodCode,
                        true, isEmptyWindow(result) ? "empty" : "");
                retryAfter.remove(coolKey);
            } catch (Exception ex) {
                log.warn("addon period export failed cid={}: {}", cid, ex.getMessage());
                rememberFail(coolKey);
            }
        }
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

    private boolean cooling(String key) {
        Long until = retryAfter.get(key);
        return until != null && until > System.currentTimeMillis();
    }

    private void rememberFail(String key) {
        retryAfter.put(key, System.currentTimeMillis() + FAIL_COOL_MS);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
