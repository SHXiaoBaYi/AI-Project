package com.base.admin.robot.order;

import com.base.admin.domain.dto.OnlineKfDebaoTraceDTO;
import com.base.admin.domain.vo.OnlineKfDebaoTraceVO;
import com.base.admin.robot.RobotProductRules;
import com.base.admin.robot.RobotReply;
import com.base.admin.robot.RobotSessionService;
import com.base.admin.service.DebaoAppService;
import com.base.admin.service.DebaoPopClient;
import com.base.admin.service.DingTalkCalendarClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ERP 订单助手：下载导入表、产品汇总快照、物流查询与 AI 话术。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderErpAssistRobotHandler {

    private static final Pattern MOBILE = Pattern.compile("1\\d{10}");

    private final RobotSessionService sessionService;
    private final OrderErpFileStore erpFileStore;
    private final OrderImportConfigService configService;
    private final OrderImportService orderImportService;
    private final OrderProductSummaryService productSummaryService;
    private final OrderSnapshotService orderSnapshotService;
    private final OrderStructuredStoreService structuredStoreService;
    private final DebaoAppService debaoAppService;
    private final DebaoPopClient debaoPopClient;
    private final OrderTraceReplyAiAssist traceReplyAiAssist;
    private final ObjectProvider<DingTalkCalendarClient> dingTalkCalendarClient;
    private final JdbcTemplate jdbc;

    public RobotReply handle(RobotSessionService.Session session, String text, String intentCode,
                             String staffId) {
        String t = text == null ? "" : text.trim();
        if ("取消".equals(t) || "算了".equals(t)) {
            sessionService.clear(session.sessionKey());
            return RobotReply.text("已退出。");
        }
        if (RobotProductRules.INTENT_ORDER_ERP_DOWNLOAD.equals(intentCode)
                || t.contains("下载") || t.contains("导入表") || t.contains("ERP表") || t.contains("导出")) {
            return downloadLatest(staffId);
        }
        if (RobotProductRules.INTENT_ORDER_ERP_PRODUCT_SNAPSHOT.equals(intentCode)
                || t.contains("产品汇总") || t.contains("时段汇总")
                || isDailyProductSummaryRequest(t)
                || (t.contains("汇总") && !t.contains("订单快照"))) {
            // 默认一天总表；明确说「时段」才出 A/B
            boolean daily = true;
            if (t.contains("时段") || t.contains("A时段") || t.contains("B时段")) {
                daily = false;
            }
            if (isDailyProductSummaryRequest(t) || t.contains("一天") || t.contains("全日")
                    || t.contains("全天") || t.contains("日汇总") || t.contains("总的")) {
                daily = true;
            }
            return sendProductSummary(staffId, daily);
        }
        if (RobotProductRules.INTENT_ORDER_ERP_SNAPSHOT.equals(intentCode)
                || t.contains("订单快照")) {
            return sendOrderSnapshot(staffId);
        }
        if (RobotProductRules.INTENT_ORDER_ERP_TRACE_REPLY.equals(intentCode)
                || t.contains("话术") || t.contains("回客户") || t.contains("回复客户")
                || OrderLogisticsUtteranceParser.looksLikeLogisticsUtterance(t)) {
            return traceWithReply(staffId, t, true);
        }
        if (RobotProductRules.INTENT_ORDER_ERP_TRACE.equals(intentCode)
                || t.contains("物流") || t.contains("轨迹") || t.contains("快递")) {
            return traceWithReply(staffId, t, t.contains("话术") || t.contains("回客户")
                    || OrderLogisticsUtteranceParser.looksLikeLogisticsUtterance(t));
        }
        return RobotReply.text("""
                我是 ERP 订单助手，可发送：
                1）下载ERP — 下载最近下单群生成的导入表
                2）一天汇总 / 产品汇总 — 本单聊发送产品维 Excel + 竖屏快照
                3）时段汇总 — 最近 A/B 时段产品维表
                4）订单快照 — 本单聊发送订单快照 Excel + 竖屏图（同收货人合并）
                5）查物流 13800138000 — 按手机号查轨迹
                6）直接粘贴跟单话术（含 SO 订单号）— 识别字段、查企得宝，并映射四类 AI 对客话术""");
    }

    private RobotReply sendOrderSnapshot(String staffId) {
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (client == null) {
            return RobotReply.text("钉钉未配置，无法发送订单快照。");
        }
        List<Map<String, Object>> arts = loadLatestOrderSnapshotArtifacts();
        if (arts.isEmpty()) {
            arts = generateAndPersistOrderSnapshotArtifacts();
        }
        if (arts.isEmpty()) {
            return RobotReply.text("暂无订单快照。请确认下单群已有订单，或等待时段汇总后再试。");
        }
        int sent = 0;
        StringBuilder detail = new StringBuilder();
        try {
            Path dir = Files.createTempDirectory("erp-order-snap-");
            for (Map<String, Object> row : arts) {
                byte[] blob = (byte[]) row.get("content_blob");
                if (blob == null || blob.length == 0) {
                    continue;
                }
                String fileName = str(row.get("file_name"));
                if (!StringUtils.hasText(fileName)) {
                    String type = str(row.get("artifact_type"));
                    fileName = "ORDER_SNAPSHOT".equals(type) ? "订单快照.png" : "订单快照.xlsx";
                }
                Path f = dir.resolve(fileName);
                Files.write(f, blob);
                var r = client.sendRobotPrivateFile(staffId, f, fileName);
                if (r.success()) {
                    sent++;
                    if (structuredStoreService != null) {
                        structuredStoreService.markArtifactPushed(
                                str(row.get("artifact_type")),
                                str(row.get("open_conversation_id")),
                                "",
                                str(row.get("biz_date")),
                                str(row.get("period_code")),
                                true, "");
                    }
                } else {
                    detail.append(fileName).append('=').append(r.message()).append(';');
                }
            }
        } catch (Exception ex) {
            return RobotReply.text("发送订单快照失败：" + ex.getMessage());
        }
        if (sent == 0) {
            return RobotReply.text("订单快照发送失败。" + detail);
        }
        return RobotReply.text("已发送订单快照（Excel + 竖屏图）共 " + sent + " 个文件到本单聊。"
                + (detail.isEmpty() ? "" : "\n部分失败：" + detail));
    }

    private List<Map<String, Object>> loadLatestOrderSnapshotArtifacts() {
        try {
            return jdbc.queryForList("""
                    SELECT artifact_type, file_name, content_blob, biz_date, period_code, open_conversation_id
                      FROM robot_order_artifact
                     WHERE artifact_type IN ('ORDER_SNAPSHOT', 'ORDER_SNAPSHOT_XLSX')
                       AND period_code IN ('A', 'B')
                       AND is_active = 1
                       AND content_blob IS NOT NULL
                     ORDER BY id DESC
                     LIMIT 4
                    """);
        } catch (Exception ex) {
            log.warn("load order snapshot artifacts failed: {}", ex.getMessage());
            return List.of();
        }
    }

    private List<Map<String, Object>> generateAndPersistOrderSnapshotArtifacts() {
        if (orderImportService == null || orderSnapshotService == null) {
            return List.of();
        }
        int ok = 0;
        List<Map<String, Object>> groups = configService.listMatchedGroups("下单");
        for (Map<String, Object> g : groups) {
            String cid = str(g.get("open_conversation_id"));
            if (!StringUtils.hasText(cid)) {
                continue;
            }
            try {
                OrderImportService.GeneratedFiles generated = orderImportService.generateForGroupWindow(cid);
                if (generated.batch().getLines().isEmpty()) {
                    continue;
                }
                OrderInboxService.PeriodLoad period = orderImportService.previousPeriodOf(cid);
                String bizDate = period.range().start().toLocalDate().toString();
                String periodCode = period.range().code();
                OrderSnapshotService.Files snap = orderSnapshotService.build(
                        generated.batch(), bizDate, periodCode);
                String label = snap.sheet().periodLabel();
                if (structuredStoreService != null) {
                    structuredStoreService.saveArtifact("ORDER_SNAPSHOT_XLSX", cid, "",
                            bizDate, periodCode, orderSnapshotService.excelFileName(label),
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                            snap.excel(), "ERP_DM");
                    structuredStoreService.saveArtifact("ORDER_SNAPSHOT", cid, "",
                            bizDate, periodCode, orderSnapshotService.pngFileName(label),
                            "image/png", snap.png(), "ERP_DM");
                }
                ok++;
            } catch (Exception ex) {
                log.warn("on-demand order snapshot failed cid={}: {}", cid, ex.getMessage());
            }
        }
        return ok == 0 ? List.of() : loadLatestOrderSnapshotArtifacts();
    }

    private static boolean isDailyProductSummaryRequest(String t) {
        if (!StringUtils.hasText(t)) {
            return false;
        }
        return t.contains("一天汇总") || t.contains("日汇总") || t.contains("全日汇总")
                || t.contains("全天汇总") || t.contains("一天的汇总") || "总的".equals(t.trim())
                || t.contains("出一份总的") || t.contains("出一份一天");
    }

    private RobotReply sendProductSummary(String staffId, boolean daily) {
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        if (client == null) {
            return RobotReply.text("钉钉未配置，无法发送产品汇总。");
        }
        // 一天汇总：始终按当前业务日现场重算，避免 20:00 仅含 A 的半成品 DAY 挡住
        List<Map<String, Object>> arts = daily
                ? generateAndPersistDailyArtifacts()
                : loadLatestProductArtifacts(false);
        if (!daily && arts.isEmpty()) {
            arts = generateAndPersistPeriodArtifacts();
        }
        if (daily && arts.isEmpty()) {
            arts = loadLatestProductArtifacts(true);
        }
        if (arts.isEmpty()) {
            return RobotReply.text(daily
                    ? "暂无一天汇总数据。请确认下单群当日已有订单。"
                    : "暂无时段汇总数据。请确认下单群已有订单，或等待时段汇总后再试。");
        }
        int sent = 0;
        StringBuilder detail = new StringBuilder();
        try {
            Path dir = Files.createTempDirectory("erp-product-");
            for (Map<String, Object> row : arts) {
                byte[] blob = (byte[]) row.get("content_blob");
                if (blob == null || blob.length == 0) {
                    continue;
                }
                String fileName = str(row.get("file_name"));
                if (!StringUtils.hasText(fileName)) {
                    String type = str(row.get("artifact_type"));
                    fileName = "PRODUCT_SNAPSHOT".equals(type) ? "产品汇总.png" : "产品汇总.xlsx";
                }
                Path f = dir.resolve(fileName);
                Files.write(f, blob);
                var r = client.sendRobotPrivateFile(staffId, f, fileName);
                if (r.success()) {
                    sent++;
                    String type = str(row.get("artifact_type"));
                    String cid = str(row.get("open_conversation_id"));
                    String bizDate = str(row.get("biz_date"));
                    String periodCode = str(row.get("period_code"));
                    if (structuredStoreService != null && StringUtils.hasText(type)) {
                        structuredStoreService.markArtifactPushed(type, cid, "", bizDate, periodCode, true, "");
                    }
                } else {
                    detail.append(fileName).append('=').append(r.message()).append(';');
                }
            }
        } catch (Exception ex) {
            return RobotReply.text("发送产品汇总失败：" + ex.getMessage());
        }
        if (sent == 0) {
            return RobotReply.text("产品汇总发送失败。" + detail);
        }
        return RobotReply.text((daily ? "已发送一天汇总" : "已发送时段汇总")
                + "（Excel + 竖屏快照）共 " + sent + " 个文件到本单聊。"
                + (detail.isEmpty() ? "" : "\n部分失败：" + detail));
    }

    private List<Map<String, Object>> loadLatestProductArtifacts(boolean daily) {
        try {
            if (daily) {
                return jdbc.queryForList("""
                        SELECT artifact_type, file_name, content_blob, biz_date, period_code, open_conversation_id
                          FROM robot_order_artifact
                         WHERE artifact_type IN ('PRODUCT_SNAPSHOT', 'PRODUCT_SUMMARY_XLSX')
                           AND period_code = 'DAY'
                           AND is_active = 1
                           AND content_blob IS NOT NULL
                         ORDER BY id DESC
                         LIMIT 4
                        """);
            }
            return jdbc.queryForList("""
                    SELECT artifact_type, file_name, content_blob, biz_date, period_code, open_conversation_id
                      FROM robot_order_artifact
                     WHERE artifact_type IN ('PRODUCT_SNAPSHOT', 'PRODUCT_SUMMARY_XLSX')
                       AND period_code IN ('A', 'B')
                       AND is_active = 1
                       AND content_blob IS NOT NULL
                     ORDER BY id DESC
                     LIMIT 4
                    """);
        } catch (Exception ex) {
            log.warn("load product artifacts failed: {}", ex.getMessage());
            return List.of();
        }
    }

    private List<Map<String, Object>> generateAndPersistPeriodArtifacts() {
        if (orderImportService == null || productSummaryService == null) {
            return List.of();
        }
        int ok = 0;
        List<Map<String, Object>> groups = configService.listMatchedGroups("下单");
        for (Map<String, Object> g : groups) {
            String cid = str(g.get("open_conversation_id"));
            if (!StringUtils.hasText(cid)) {
                continue;
            }
            try {
                OrderImportService.GeneratedFiles generated = orderImportService.generateForGroupWindow(cid);
                if (generated.batch().getLines().isEmpty()) {
                    continue;
                }
                OrderInboxService.PeriodLoad period = orderImportService.previousPeriodOf(cid);
                String bizDate = period.range().start().toLocalDate().toString();
                String periodCode = period.range().code();
                persistSummary(cid, bizDate, periodCode, generated);
                ok++;
            } catch (Exception ex) {
                log.warn("on-demand period product summary failed cid={}: {}", cid, ex.getMessage());
            }
        }
        return ok == 0 ? List.of() : loadLatestProductArtifacts(false);
    }

    private List<Map<String, Object>> generateAndPersistDailyArtifacts() {
        if (orderImportService == null || productSummaryService == null) {
            return List.of();
        }
        // 业务日：当前所属 D（<14:00 仍算昨日起的 A+B 周期）
        LocalDate day = OrderShipPeriod.businessDayOf(java.time.LocalDateTime.now(OrderPeriodExportScheduler.ZONE));
        int ok = 0;
        List<Map<String, Object>> groups = configService.listMatchedGroups("下单");
        for (Map<String, Object> g : groups) {
            String cid = str(g.get("open_conversation_id"));
            if (!StringUtils.hasText(cid)) {
                continue;
            }
            try {
                LocalDate useDay = day;
                OrderImportService.GeneratedFiles generated = orderImportService.generateForGroupDay(cid, useDay);
                if (generated.batch().getLines().isEmpty()) {
                    // 当前业务日尚空，回退上一完整业务日
                    useDay = day.minusDays(1);
                    generated = orderImportService.generateForGroupDay(cid, useDay);
                }
                if (generated.batch().getLines().isEmpty()) {
                    continue;
                }
                persistSummary(cid, useDay.toString(), "DAY", generated);
                ok++;
            } catch (Exception ex) {
                log.warn("on-demand daily product summary failed cid={}: {}", cid, ex.getMessage());
            }
        }
        return ok == 0 ? List.of() : loadLatestProductArtifacts(true);
    }

    private void persistSummary(String cid, String bizDate, String periodCode,
                                OrderImportService.GeneratedFiles generated) throws Exception {
        OrderProductSummaryService.Files product = productSummaryService.build(
                generated.batch(), bizDate, periodCode);
        String label = product.sheet().periodLabel();
        if (structuredStoreService == null) {
            return;
        }
        structuredStoreService.saveArtifact("PRODUCT_SUMMARY_XLSX", cid, "",
                bizDate, periodCode, productSummaryService.excelFileName(label),
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                product.excel(), "ERP_DM");
        structuredStoreService.saveArtifact("PRODUCT_SNAPSHOT", cid, "",
                bizDate, periodCode, productSummaryService.pngFileName(label),
                "image/png", product.png(), "ERP_DM");
    }

    private RobotReply downloadLatest(String staffId) {
        List<Map<String, Object>> groups = configService.listMatchedGroups("下单");
        if (groups.isEmpty()) {
            return RobotReply.text("尚未建档下单群，请先在下单群 @ 小灵通收集订单并等待时段汇总。");
        }
        DingTalkCalendarClient client = dingTalkCalendarClient.getIfAvailable();
        int sent = 0;
        StringBuilder detail = new StringBuilder();
        for (Map<String, Object> g : groups) {
            String cid = str(g.get("open_conversation_id"));
            String title = str(g.get("title"));
            if (!StringUtils.hasText(cid)) {
                continue;
            }
            OrderErpFileStore.StoredErpFiles stored = erpFileStore == null ? null : erpFileStore.load(cid);
            if (stored == null) {
                continue;
            }
            try {
                Path dir = Files.createTempDirectory("erp-assist-");
                if (stored.boutique() != null && stored.boutique().length > 0 && client != null) {
                    Path f = dir.resolve("ERP-精品门店订单导入表格.xls");
                    Files.write(f, stored.boutique());
                    var r = client.sendRobotPrivateFile(staffId, f, title + "-ERP-精品.xls");
                    if (r.success()) {
                        sent++;
                    } else {
                        detail.append(title).append("精品失败；");
                    }
                }
                if (stored.cold() != null && stored.cold().length > 0 && client != null) {
                    Path f = dir.resolve("ERP-冷鲜顺丰导入表格.xls");
                    Files.write(f, stored.cold());
                    var r = client.sendRobotPrivateFile(staffId, f, title + "-ERP-冷鲜.xls");
                    if (r.success()) {
                        sent++;
                    } else {
                        detail.append(title).append("冷鲜失败；");
                    }
                }
            } catch (Exception ex) {
                detail.append(title).append('=').append(ex.getMessage()).append(';');
            }
        }
        if (sent == 0) {
            return RobotReply.text("没有可下载的 ERP 导入表。"
                    + (detail.isEmpty() ? "请等待下单群时段自动汇总。" : detail.toString()));
        }
        return RobotReply.text("已发送 " + sent + " 个导入文件到本单聊。"
                + (detail.isEmpty() ? "" : "\n部分失败：" + detail));
    }

    private RobotReply traceWithReply(String staffId, String text, boolean wantReply) {
        List<OrderLogisticsUtteranceParser.Parsed> parsedList = OrderLogisticsUtteranceParser.parseAll(text);
        if (parsedList.isEmpty()) {
            Matcher m = MOBILE.matcher(text == null ? "" : text);
            if (!m.find()) {
                return RobotReply.text("请粘贴跟单话术（含订单号 SO…）或带上手机号，例如：查物流 13800138000");
            }
            parsedList = List.of(new OrderLogisticsUtteranceParser.Parsed(
                    "", "", "", m.group(), "", "", "", "", text, text));
        }
        StringBuilder all = new StringBuilder();
        int ok = 0;
        for (OrderLogisticsUtteranceParser.Parsed parsed : parsedList) {
            try {
                all.append(handleOneLogistics(staffId, parsed, wantReply)).append("\n\n---\n\n");
                ok++;
            } catch (Exception ex) {
                logLogistics(staffId, parsed.mobile(), parsed.raw(), "", "", "", false, ex.getMessage());
                all.append("### 订单 ").append(nullToEmpty(parsed.orderNo())).append("\n")
                        .append("查物流失败：")
                        .append(ex.getMessage() == null ? "请稍后重试" : ex.getMessage())
                        .append("\n\n---\n\n");
            }
        }
        if (ok == 0 && all.isEmpty()) {
            return RobotReply.text("未能识别有效订单号或手机号。");
        }
        return RobotReply.text(all.toString().trim());
    }

    private String handleOneLogistics(String staffId, OrderLogisticsUtteranceParser.Parsed parsed,
                                      boolean wantReply) {
        String utteranceFacts = OrderLogisticsUtteranceParser.toFacts(parsed);
        OnlineKfDebaoTraceVO vo = debaoPopClient.traceByKeys(
                debaoAppService.requireStored(),
                parsed.mobile(),
                parsed.orderNo(),
                "");
        // 单号未命中且有手机号时，回退按手机号再查
        if ((vo.getOrders() == null || vo.getOrders().isEmpty())
                && StringUtils.hasText(parsed.mobile())
                && StringUtils.hasText(parsed.orderNo())) {
            OnlineKfDebaoTraceDTO dto = new OnlineKfDebaoTraceDTO();
            dto.setMobile(parsed.mobile());
            dto.setOnlyDelivered(false);
            vo = debaoPopClient.traceByMobile(dto, debaoAppService.requireStored());
        }
        String orderFacts = summarizeTrace(vo, parsed);
        String traceFacts = summarizeRoutes(vo);
        if (StringUtils.hasText(vo.getError()) && (vo.getOrders() == null || vo.getOrders().isEmpty())) {
            return "### 订单 " + nullToEmpty(parsed.orderNo()) + "\n查询失败：" + vo.getError()
                    + "\n\n话术识别：\n" + utteranceFacts;
        }
        String header = "### 订单信息\n\n" + orderFacts;
        if (!wantReply) {
            logLogistics(staffId, parsed.mobile(), orderFacts, traceFacts, "", header, true, "");
            return header + (StringUtils.hasText(traceFacts) ? "\n\n### 物流轨迹\n\n" + traceFacts : "");
        }
        if (!traceReplyAiAssist.available()) {
            return header + "\n\n### 物流轨迹\n\n" + nullToEmpty(traceFacts)
                    + "\n\n（AI 话术未启用，已仅返回订单/轨迹事实）";
        }
        var ai = traceReplyAiAssist.analyze(parsed.mobile(), utteranceFacts, orderFacts, traceFacts);
        if (ai.isEmpty()) {
            logLogistics(staffId, parsed.mobile(), orderFacts, traceFacts, "UNKNOWN", orderFacts, false, "ai empty");
            return header + "\n\n### 物流轨迹\n\n" + nullToEmpty(traceFacts)
                    + "\n\n未能生成标准话术，请人工跟进。";
        }
        var r = ai.get();
        logLogistics(staffId, parsed.mobile(), orderFacts, traceFacts, r.intent(), r.reply(), true, "");
        return header
                + "\n\n### 物流场景：" + r.intent()
                + "\n\n" + r.reply()
                + (StringUtils.hasText(traceFacts) ? "\n\n### 物流轨迹\n\n" + traceFacts : "");
    }

    private String summarizeTrace(OnlineKfDebaoTraceVO vo, OrderLogisticsUtteranceParser.Parsed parsed) {
        StringBuilder sb = new StringBuilder();
        if (parsed != null) {
            String uf = OrderLogisticsUtteranceParser.toFacts(parsed);
            if (StringUtils.hasText(uf)) {
                sb.append(uf).append('\n');
            }
        }
        if (vo == null) {
            sb.append("企得宝：无结果");
            return sb.toString().trim();
        }
        if (StringUtils.hasText(vo.getError())) {
            sb.append("企得宝提示：").append(vo.getError()).append('\n');
        }
        if (vo.getOrders() == null || vo.getOrders().isEmpty()) {
            sb.append("企得宝：未命中订单。");
            return sb.toString().trim();
        }
        int i = 1;
        for (OnlineKfDebaoTraceVO.OrderTrace ot : vo.getOrders()) {
            sb.append(i++).append(". 订单号：").append(nullToEmpty(ot.getOrderNo()));
            if (StringUtils.hasText(ot.getTradeNo())) {
                sb.append(" / 交易号：").append(ot.getTradeNo());
            }
            sb.append('\n');
            if (StringUtils.hasText(ot.getShopName())) {
                sb.append("   店铺：").append(ot.getShopName()).append('\n');
            }
            sb.append("   收件：").append(nullToEmpty(ot.getReceiverName()))
                    .append(' ').append(nullToEmpty(ot.getReceiverMobile())).append('\n');
            if (StringUtils.hasText(ot.getReceiverRegion()) || StringUtils.hasText(ot.getReceiverAddress())) {
                sb.append("   地址：").append(nullToEmpty(ot.getReceiverRegion()))
                        .append(' ').append(nullToEmpty(ot.getReceiverAddress())).append('\n');
            }
            if (StringUtils.hasText(ot.getGoodsSummary())) {
                sb.append("   商品：").append(ot.getGoodsSummary()).append('\n');
            }
            if (StringUtils.hasText(ot.getSellerMessage())) {
                sb.append("   跟单备注：").append(ot.getSellerMessage()).append('\n');
            }
            if (StringUtils.hasText(ot.getLogisticsNo())) {
                sb.append("   运单：").append(ot.getLogisticsNo());
                if (StringUtils.hasText(ot.getSystemLogisticsCompanyCode())) {
                    sb.append("（").append(ot.getSystemLogisticsCompanyCode()).append('）');
                }
                sb.append('\n');
            }
            if (StringUtils.hasText(ot.getWarehouseName())) {
                sb.append("   仓库：").append(ot.getWarehouseName()).append('\n');
            }
            if (StringUtils.hasText(ot.getDeliveryDate())) {
                sb.append("   发货时间：").append(ot.getDeliveryDate()).append('\n');
            }
            if (StringUtils.hasText(ot.getError())) {
                sb.append("   轨迹错误：").append(ot.getError()).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private String summarizeRoutes(OnlineKfDebaoTraceVO vo) {
        if (vo == null || vo.getOrders() == null || vo.getOrders().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (OnlineKfDebaoTraceVO.OrderTrace ot : vo.getOrders()) {
            if (ot.getTraces() == null || ot.getTraces().isEmpty()) {
                continue;
            }
            sb.append("订单 ").append(nullToEmpty(ot.getOrderNo())).append("：\n");
            int n = 0;
            for (OnlineKfDebaoTraceVO.RouteNode r : ot.getTraces()) {
                if (n++ >= 10) {
                    break;
                }
                sb.append(" - ").append(nullToEmpty(r.getAcceptTime())).append(' ')
                        .append(StringUtils.hasText(r.getRemark()) ? r.getRemark() : nullToEmpty(r.getAcceptAddress()))
                        .append('\n');
            }
        }
        return sb.toString().trim();
    }

    private void logLogistics(String staffId, String mobile, String orderJson, String traceJson,
                              String intent, String reply, boolean ok, String err) {
        try {
            jdbc.update("""
                    INSERT INTO robot_logistics_query_log
                      (staff_id, query_mobile, order_snapshot_json, trace_json, ai_intent,
                       reply_text, success, error_msg, is_active)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1)
                    """, nullToEmpty(staffId), nullToEmpty(mobile), orderJson, traceJson,
                    nullToEmpty(intent), reply, ok ? 1 : 0, nullToEmpty(err));
        } catch (Exception ex) {
            log.debug("logistics log skipped: {}", ex.getMessage());
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
