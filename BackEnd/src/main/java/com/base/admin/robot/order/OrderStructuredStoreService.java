package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * 导单结构化落库：batch / line / raw / change_log / artifact。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderStructuredStoreService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final JdbcTemplate jdbc;
    private final OrderTextParser textParser;
    private final OrderProductClassifier productClassifier;
    private final OrderTradeNoService tradeNoService;

    public void saveRawAndLines(String agentCode, String sourceType, String conversationType,
                                String openConversationId, String staffId, String msgId,
                                String rawType, String fileName, String content, boolean mentioned) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(content)) {
            return;
        }
        if (!mentioned) {
            return;
        }
        String body = content.trim();
        if (body.length() > 50000) {
            body = body.substring(0, 50000);
        }
        String period = currentPeriodCode();
        String bizDate = LocalDate.now().format(DAY);
        Long batchId = insertBatch(agentCode, sourceType, openConversationId, conversationType,
                staffId, bizDate, period);
        insertRaw(batchId, openConversationId, staffId, agentCode, msgId, rawType, fileName, body, mentioned);
        if (!textParser.looksLikeOrderText(body) && !OrderWindowMerger.isCorrectionMessage(body)) {
            return;
        }
        if (OrderWindowMerger.isCorrectionMessage(body) || OrderWindowMerger.looksLikeCorrection(body)) {
            insertChangeLog(openConversationId, staffId, msgId, body);
            return;
        }
        OrderBatch batch = textParser.parse(body);
        int n = 0;
        String mid = StringUtils.hasText(msgId) ? msgId.trim() : UUID.randomUUID().toString();
        for (OrderLine line : batch.getLines()) {
            if (line == null) {
                continue;
            }
            insertLine(batchId, openConversationId, staffId, sourceType, mid, line, bizDate, period, body);
            n++;
        }
        if (batchId != null && n > 0) {
            jdbc.update("UPDATE robot_order_batch SET line_count = ?, status = 'READY' WHERE id = ?", n, batchId);
        }
    }

    public void saveArtifact(String artifactType, String openConversationId, String staffId,
                             String bizDate, String periodCode, String fileName, String contentType,
                             byte[] blob, String pushTarget) {
        String no = "ART" + System.currentTimeMillis() + UUID.randomUUID().toString().substring(0, 6);
        try {
            jdbc.update("""
                    INSERT INTO robot_order_artifact
                      (artifact_no, artifact_type, open_conversation_id, staff_id, biz_date, period_code,
                       file_name, content_type, content_blob, push_status, push_target, is_active)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, 1)
                    """, no, artifactType,
                    nullToEmpty(openConversationId), nullToEmpty(staffId),
                    nullToEmpty(bizDate), nullToEmpty(periodCode),
                    nullToEmpty(fileName), nullToEmpty(contentType), blob, nullToEmpty(pushTarget));
        } catch (Exception ex) {
            log.warn("save artifact failed: {}", ex.getMessage());
        }
    }

    public void markArtifactPushed(String artifactType, String openConversationId, String staffId,
                                   String bizDate, String periodCode, boolean ok, String error) {
        jdbc.update("""
                UPDATE robot_order_artifact
                   SET push_status = ?, push_error = ?, pushed_at = NOW()
                 WHERE artifact_type = ?
                   AND open_conversation_id = ?
                   AND staff_id = ?
                   AND biz_date = ?
                   AND period_code = ?
                   AND is_active = 1
                 ORDER BY id DESC
                 LIMIT 1
                """, ok ? "SENT" : "FAILED", error == null ? "" : error,
                artifactType, nullToEmpty(openConversationId), nullToEmpty(staffId),
                nullToEmpty(bizDate), nullToEmpty(periodCode));
    }

    public boolean artifactAlreadySent(String artifactType, String openConversationId, String staffId,
                                       String bizDate, String periodCode) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(1) FROM robot_order_artifact
                 WHERE artifact_type = ?
                   AND open_conversation_id = ?
                   AND staff_id = ?
                   AND biz_date = ?
                   AND period_code = ?
                   AND push_status = 'SENT'
                   AND is_active = 1
                """, Integer.class, artifactType, nullToEmpty(openConversationId), nullToEmpty(staffId),
                nullToEmpty(bizDate), nullToEmpty(periodCode));
        return n != null && n > 0;
    }

    /** 手动收录或改正收录时间后，让这一条消息的订单行和批次落到指定时刻。 */
    public void stampCollectedAt(String openConversationId, String msgId, java.time.LocalDateTime collectedAt,
                                 String bizDate, String periodCode) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(msgId) || collectedAt == null) {
            return;
        }
        java.sql.Timestamp ts = java.sql.Timestamp.valueOf(collectedAt);
        jdbc.update("""
                UPDATE robot_order_line
                   SET create_time = ?, biz_date = ?, period_code = ?
                 WHERE open_conversation_id = ? AND source_msg_id = ? AND is_active = 1
                """, ts, nullToEmpty(bizDate), nullToEmpty(periodCode), openConversationId.trim(), msgId.trim());
        jdbc.update("""
                UPDATE robot_order_batch b
                  JOIN robot_order_line l ON l.batch_id = b.id
                   SET b.create_time = ?, b.biz_date = ?, b.period_code = ?
                 WHERE l.open_conversation_id = ? AND l.source_msg_id = ? AND l.is_active = 1
                """, ts, nullToEmpty(bizDate), nullToEmpty(periodCode), openConversationId.trim(), msgId.trim());
    }

    private Long insertBatch(String agentCode, String sourceType, String cid, String convType,
                             String staffId, String bizDate, String period) {
        String no = "B" + System.currentTimeMillis() + UUID.randomUUID().toString().substring(0, 6);
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO robot_order_batch
                      (batch_no, agent_code, source_type, open_conversation_id, conversation_type,
                       staff_id, biz_date, period_code, status, line_count, is_active)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', 0, 1)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, no);
            ps.setString(2, nullToEmpty(agentCode));
            ps.setString(3, nullToEmpty(sourceType));
            ps.setString(4, nullToEmpty(cid));
            ps.setString(5, nullToEmpty(convType));
            ps.setString(6, nullToEmpty(staffId));
            ps.setString(7, bizDate);
            ps.setString(8, period);
            return ps;
        }, keys);
        Number id = keys.getKey();
        return id == null ? null : id.longValue();
    }

    private void insertRaw(Long batchId, String cid, String staffId, String agentCode, String msgId,
                           String rawType, String fileName, String content, boolean mentioned) {
        String mid = StringUtils.hasText(msgId) ? msgId.trim() : UUID.randomUUID().toString();
        try {
            jdbc.update("""
                    INSERT INTO robot_order_raw
                      (batch_id, open_conversation_id, staff_id, agent_code, msg_id, raw_type,
                       file_name, content, mentioned, create_at, is_active)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
                    ON DUPLICATE KEY UPDATE content = VALUES(content), batch_id = VALUES(batch_id)
                    """, batchId, nullToEmpty(cid), nullToEmpty(staffId), nullToEmpty(agentCode),
                    mid, nullToEmpty(rawType), nullToEmpty(fileName), content, mentioned ? 1 : 0,
                    System.currentTimeMillis());
        } catch (Exception ex) {
            log.warn("insert order raw failed: {}", ex.getMessage());
        }
    }

    private void insertLine(Long batchId, String cid, String staffId, String sourceType, String msgId,
                            OrderLine line, String bizDate, String period, String normalized) {
        String key = lineKey(line);
        boolean cold = productClassifier != null && productClassifier.isColdFresh(line);
        try {
            jdbc.update("""
                    INSERT INTO robot_order_line
                      (batch_id, open_conversation_id, staff_id, source_type, source_msg_id, line_key,
                       seq_no, trade_no, sender_name, sender_mobile, receiver_name, receiver_mobile,
                       raw_address, full_address, province, city, district, detail_address, address_status,
                       product_name, goods_code, goods_spec, quantity, unit_price, amount, freight, remark,
                       salesperson, member_name, member_mobile, cold_fresh, normalized_text,
                       biz_date, period_code, status, is_active)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?, 'ACTIVE', 1)
                    ON DUPLICATE KEY UPDATE
                      product_name = VALUES(product_name),
                      quantity = VALUES(quantity),
                      raw_address = VALUES(raw_address),
                      remark = VALUES(remark),
                      salesperson = VALUES(salesperson),
                      member_name = VALUES(member_name),
                      member_mobile = VALUES(member_mobile),
                      status = 'ACTIVE',
                      update_time = NOW()
                    """,
                    batchId, nullToEmpty(cid), nullToEmpty(staffId), nullToEmpty(sourceType), msgId, key,
                    line.getSeq(), nullToEmpty(line.getTradeNo()),
                    nullToEmpty(line.getSenderName()), nullToEmpty(line.getSenderMobile()),
                    nullToEmpty(line.getReceiverName()), nullToEmpty(line.getReceiverMobile()),
                    truncate(line.getRawAddress(), 500), truncate(line.getFullAddress(), 500),
                    nullToEmpty(line.getProvince()), nullToEmpty(line.getCity()),
                    nullToEmpty(line.getDistrict()), truncate(line.getDetailAddress(), 500),
                    line.getAddressStatus() == null ? "" : line.getAddressStatus().name(),
                    truncate(line.getProductName(), 200), nullToEmpty(line.getGoodsCode()),
                    truncate(line.getGoodsSpec(), 200),
                    line.getQuantity(), line.getUnitPrice(), line.getAmount(), line.getFreight(),
                    truncate(line.getRemark(), 500), nullToEmpty(line.getSalesperson()),
                    nullToEmpty(line.getMemberName()), nullToEmpty(line.getBuyerNick()),
                    cold ? 1 : 0, normalized, bizDate, period);
        } catch (Exception ex) {
            log.warn("insert order line failed: {}", ex.getMessage());
        }
    }

    private void insertChangeLog(String cid, String staffId, String msgId, String text) {
        try {
            jdbc.update("""
                    INSERT INTO robot_order_change_log
                      (open_conversation_id, staff_id, msg_id, change_summary, raw_text, is_active)
                    VALUES (?, ?, ?, ?, ?, 1)
                    """, nullToEmpty(cid), nullToEmpty(staffId),
                    StringUtils.hasText(msgId) ? msgId.trim() : "",
                    truncate(text, 1000), text);
        } catch (Exception ex) {
            log.warn("insert change log failed: {}", ex.getMessage());
        }
    }

    private String currentPeriodCode() {
        if (tradeNoService != null) {
            return tradeNoService.currentPeriod(LocalTime.now());
        }
        return OrderTradeNoService.defaultPeriod(LocalTime.now());
    }

    private static String lineKey(OrderLine line) {
        return truncate((nullToEmpty(line.getReceiverName()) + "|"
                + nullToEmpty(line.getReceiverMobile()) + "|"
                + nullToEmpty(line.getProductName())).replaceAll("\\s+", ""), 190);
    }

    private static String truncate(String s, int max) {
        String v = nullToEmpty(s);
        return v.length() <= max ? v : v.substring(0, max);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s.trim();
    }
}
