package com.base.admin.robot.order;

import com.base.admin.domain.vo.RobotOrderImportRuleVO;
import com.base.admin.service.DingTalkOpenApiGuard;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderPeriodExportSchedulerQuotaTest {

    @Test
    void alreadySentPeriodDoesNotReloadGroupFiles() {
        OrderImportConfigService config = mock(OrderImportConfigService.class);
        OrderImportRobotHandler handler = mock(OrderImportRobotHandler.class);
        OrderStructuredStoreService store = mock(OrderStructuredStoreService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OrderCollectGate gate = mock(OrderCollectGate.class);

        RobotOrderImportRuleVO rule = new RobotOrderImportRuleVO();
        rule.setId(1L);
        rule.setEnabled(1);
        rule.setUnifyChangeEnabled(1);
        rule.setGroupTitleKeyword("下单");

        when(config.listRules()).thenReturn(List.of(rule));
        when(config.listPeriods(1L)).thenReturn(List.of());
        when(config.listMatchedGroups("下单")).thenReturn(List.of(
                Map.of("open_conversation_id", "cid-test", "title", "测试下单群")));
        when(config.matchRuleId("cid-test")).thenReturn(1L);
        when(jdbc.update(anyString(), any(), any(), any())).thenReturn(0);
        when(store.artifactAlreadySent(eq("ERP_PERIOD_PUSH"), eq("cid-test"), eq(""), anyString(), anyString()))
                .thenReturn(true);
        when(store.artifactAlreadySent(eq("ERP_ADDON_PUSH"), eq("cid-test"), eq(""), anyString(), anyString()))
                .thenReturn(true);

        DingTalkOpenApiGuard guard = mock(DingTalkOpenApiGuard.class);
        OrderPeriodExportScheduler scheduler = new OrderPeriodExportScheduler(config, handler, store, jdbc, gate, guard);
        scheduler.tickPeriodEdges();

        verify(handler, never()).previousPeriod(anyString());
        verify(handler, never()).exportGroupWindowSilent(anyString());
        verify(gate, never()).await(anyString());
    }

    @Test
    void unsentPeriodExportsWithoutUsingPreviousPeriodLoad() {
        OrderImportConfigService config = mock(OrderImportConfigService.class);
        OrderImportRobotHandler handler = mock(OrderImportRobotHandler.class);
        OrderStructuredStoreService store = mock(OrderStructuredStoreService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OrderCollectGate gate = mock(OrderCollectGate.class);

        RobotOrderImportRuleVO rule = new RobotOrderImportRuleVO();
        rule.setId(1L);
        rule.setEnabled(1);
        rule.setUnifyChangeEnabled(1);
        rule.setGroupTitleKeyword("下单");

        when(config.listRules()).thenReturn(List.of(rule));
        when(config.listPeriods(1L)).thenReturn(List.of());
        when(config.listMatchedGroups("下单")).thenReturn(List.of(
                Map.of("open_conversation_id", "cid-test", "title", "测试下单群")));
        when(config.matchRuleId("cid-test")).thenReturn(1L);
        when(jdbc.update(anyString(), any(), any(), any())).thenReturn(0);
        when(store.artifactAlreadySent(eq("ERP_PERIOD_PUSH"), eq("cid-test"), eq(""), anyString(), anyString()))
                .thenReturn(false);
        when(store.artifactAlreadySent(eq("ERP_ADDON_PUSH"), eq("cid-test"), eq(""), anyString(), anyString()))
                .thenReturn(true);
        when(handler.exportGroupWindowSilent("cid-test")).thenReturn("窗口内无订单");

        DingTalkOpenApiGuard guard = mock(DingTalkOpenApiGuard.class);
        OrderPeriodExportScheduler scheduler = new OrderPeriodExportScheduler(config, handler, store, jdbc, gate, guard);
        scheduler.tickPeriodEdges();

        verify(handler, never()).previousPeriod(anyString());
        verify(handler).exportGroupWindowSilent("cid-test");
        verify(gate).await("cid-test");
    }

    @Test
    void failedPeriodExportWaitsBeforeRetry() {
        OrderImportConfigService config = mock(OrderImportConfigService.class);
        OrderImportRobotHandler handler = mock(OrderImportRobotHandler.class);
        OrderStructuredStoreService store = mock(OrderStructuredStoreService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OrderCollectGate gate = mock(OrderCollectGate.class);
        DingTalkOpenApiGuard guard = mock(DingTalkOpenApiGuard.class);

        RobotOrderImportRuleVO rule = new RobotOrderImportRuleVO();
        rule.setId(1L);
        rule.setEnabled(1);
        rule.setUnifyChangeEnabled(1);
        rule.setGroupTitleKeyword("下单");

        when(config.listRules()).thenReturn(List.of(rule));
        when(config.listPeriods(1L)).thenReturn(List.of());
        when(config.listMatchedGroups("下单")).thenReturn(List.of(
                Map.of("open_conversation_id", "cid-test", "title", "测试下单群")));
        when(config.matchRuleId("cid-test")).thenReturn(1L);
        when(jdbc.update(anyString(), any(), any(), any())).thenReturn(0);
        when(store.artifactAlreadySent(eq("ERP_PERIOD_PUSH"), eq("cid-test"), eq(""), anyString(), anyString()))
                .thenReturn(false);
        when(store.artifactAlreadySent(eq("ERP_ADDON_PUSH"), eq("cid-test"), eq(""), anyString(), anyString()))
                .thenReturn(true);
        when(handler.exportGroupWindowSilent("cid-test")).thenReturn("失败：钉钉未配置");

        OrderPeriodExportScheduler scheduler = new OrderPeriodExportScheduler(config, handler, store, jdbc, gate, guard);
        scheduler.tickPeriodEdges();
        scheduler.tickPeriodEdges();

        verify(handler, times(1)).exportGroupWindowSilent("cid-test");
    }
}
