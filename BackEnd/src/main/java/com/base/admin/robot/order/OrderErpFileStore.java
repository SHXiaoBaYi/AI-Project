package com.base.admin.robot.order;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.Timestamp;
import java.time.LocalDateTime;

/**
 * 保存本群最近一次生成的 ERP 精品 / 冷鲜顺丰导入表，供核对发货单后按表内数据写入企得宝。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderErpFileStore {

    private final JdbcTemplate jdbc;

    public record StoredErpFiles(byte[] boutique, byte[] cold, LocalDateTime generatedAt, boolean imported) {
    }

    public void save(String openConversationId, byte[] boutique, byte[] cold) {
        if (!StringUtils.hasText(openConversationId)) {
            return;
        }
        byte[] boutiqueBytes = boutique == null || boutique.length == 0 ? null : boutique;
        byte[] coldBytes = cold == null || cold.length == 0 ? null : cold;
        try {
            jdbc.update("""
                    INSERT INTO robot_order_erp_file
                      (open_conversation_id, boutique_erp, cold_erp, generated_at, imported, is_active)
                    VALUES (?, ?, ?, NOW(), 0, 1)
                    ON DUPLICATE KEY UPDATE
                      boutique_erp = VALUES(boutique_erp),
                      cold_erp = VALUES(cold_erp),
                      generated_at = NOW(),
                      imported = 0,
                      is_active = 1
                    """, openConversationId.trim(), boutiqueBytes, coldBytes);
        } catch (Exception ex) {
            log.warn("save erp files failed cid={}: {}", openConversationId, ex.getMessage());
        }
    }

    public StoredErpFiles load(String openConversationId) {
        if (!StringUtils.hasText(openConversationId)) {
            return null;
        }
        try {
            return jdbc.query("""
                    SELECT boutique_erp, cold_erp, generated_at, imported
                      FROM robot_order_erp_file
                     WHERE open_conversation_id = ? AND is_active = 1
                    """, rs -> {
                if (!rs.next()) {
                    return null;
                }
                Timestamp ts = rs.getTimestamp("generated_at");
                return new StoredErpFiles(
                        rs.getBytes("boutique_erp"),
                        rs.getBytes("cold_erp"),
                        ts == null ? null : ts.toLocalDateTime(),
                        rs.getInt("imported") == 1);
            }, openConversationId.trim());
        } catch (Exception ex) {
            log.warn("load erp files failed cid={}: {}", openConversationId, ex.getMessage());
            return null;
        }
    }

    public void markImported(String openConversationId) {
        if (!StringUtils.hasText(openConversationId)) {
            return;
        }
        jdbc.update("""
                UPDATE robot_order_erp_file SET imported = 1
                 WHERE open_conversation_id = ? AND is_active = 1
                """, openConversationId.trim());
    }
}
