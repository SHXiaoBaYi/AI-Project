package com.base.admin.robot.order;

import com.base.admin.domain.vo.RobotOrderTesterPurgeVO;
import com.base.admin.exception.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 清除指定测试人与三个导单机器人的对话脏数据。
 * 正式使用后仍然只清这个人，不碰其他人的下单记录。
 */
@Service
public class OrderTesterDataPurgeService {

    /** 开发阶段用这三个机器人做联调的人。一键清理始终只针对他。 */
    public static final String TESTER_NAME = "王方扬";

    private static final List<String> STAFF_TABLES = List.of(
            "robot_message_log",
            "robot_session",
            "robot_order_inbox",
            "robot_order_group_msg",
            "robot_order_unmentioned",
            "robot_order_raw",
            "robot_order_line",
            "robot_order_change_log",
            "robot_order_artifact",
            "robot_order_batch",
            "robot_logistics_query_log"
    );

    private static final List<String> CONVERSATION_TABLES = List.of(
            "robot_message_log",
            "robot_session",
            "robot_order_inbox",
            "robot_order_group_msg",
            "robot_order_unmentioned",
            "robot_order_raw",
            "robot_order_line",
            "robot_order_change_log",
            "robot_order_artifact",
            "robot_order_batch",
            "robot_order_erp_file",
            "robot_order_group_state"
    );

    private final JdbcTemplate jdbc;

    public OrderTesterDataPurgeService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public RobotOrderTesterPurgeVO purgeTesterConversations() {
        List<String> staffIds = findTesterStaffIds();
        if (staffIds.isEmpty()) {
            throw new BusinessException("没有找到「" + TESTER_NAME + "」的钉钉账号，未删除任何数据");
        }
        int deleted = 0;
        List<String> privateCids = privateConversationIds(staffIds);
        deleted += deleteLinesOfBatches(staffIds, privateCids);
        for (String table : STAFF_TABLES) {
            deleted += deleteIn(table, "staff_id", staffIds);
        }
        deleted += deleteNick(TESTER_NAME);
        for (String table : CONVERSATION_TABLES) {
            deleted += deleteIn(table, "open_conversation_id", privateCids);
        }
        RobotOrderTesterPurgeVO vo = new RobotOrderTesterPurgeVO();
        vo.setAccountCount(staffIds.size());
        vo.setDeletedRows(deleted);
        vo.setMessage(deleted == 0
                ? "「" + TESTER_NAME + "」和三个机器人之间没有可清除的测试数据。"
                : "已清除「" + TESTER_NAME + "」与发货单、小灵通、ERP 订单助手的测试对话，共 " + deleted + " 行。其他人的订单未动。");
        return vo;
    }

    private List<String> findTesterStaffIds() {
        return jdbc.query("""
                SELECT DISTINCT d.dingtalk_user_id
                  FROM hr_user_dingtalk d
                  INNER JOIN sys_user u ON u.user_id = d.user_id
                 WHERE d.is_active = 1
                   AND d.dingtalk_user_id IS NOT NULL
                   AND d.dingtalk_user_id <> ''
                   AND (u.nickname = ? OR u.username = ?)
                """, (rs, rowNum) -> rs.getString(1), TESTER_NAME, TESTER_NAME);
    }

    /** 单聊会话：不在已建档群里的会话整段清掉，避免机器人回复行因没有员工号而留下。 */
    private List<String> privateConversationIds(List<String> staffIds) {
        if (staffIds.isEmpty() || !tableExists("robot_message_log")) {
            return List.of();
        }
        String in = placeholders(staffIds.size());
        List<Object> args = new ArrayList<>(staffIds);
        String sql = """
                SELECT DISTINCT open_conversation_id
                  FROM robot_message_log
                 WHERE staff_id IN (%s)
                   AND open_conversation_id <> ''
                   AND (conversation_type = '1' OR conversation_type = '')
                """.formatted(in);
        if (tableExists("robot_group_profile")) {
            sql += " AND open_conversation_id NOT IN (SELECT open_conversation_id FROM robot_group_profile)";
        }
        Set<String> ids = new LinkedHashSet<>(jdbc.query(sql, (rs, rowNum) -> rs.getString(1), args.toArray()));
        return ids.stream().filter(StringUtils::hasText).toList();
    }

    private int deleteLinesOfBatches(List<String> staffIds, List<String> privateCids) {
        if (!tableExists("robot_order_line") || !tableExists("robot_order_batch")) {
            return 0;
        }
        int n = 0;
        if (!staffIds.isEmpty()) {
            String in = placeholders(staffIds.size());
            n += jdbc.update("""
                    DELETE FROM robot_order_line
                     WHERE batch_id IN (SELECT id FROM (
                            SELECT id FROM robot_order_batch WHERE staff_id IN (%s)
                        ) t)
                    """.formatted(in), staffIds.toArray());
        }
        if (!privateCids.isEmpty()) {
            String in = placeholders(privateCids.size());
            n += jdbc.update("""
                    DELETE FROM robot_order_line
                     WHERE batch_id IN (SELECT id FROM (
                            SELECT id FROM robot_order_batch WHERE open_conversation_id IN (%s)
                        ) t)
                    """.formatted(in), privateCids.toArray());
        }
        return n;
    }

    private int deleteNick(String nick) {
        if (!tableExists("robot_order_group_msg")) {
            return 0;
        }
        return jdbc.update("DELETE FROM robot_order_group_msg WHERE sender_nick = ?", nick);
    }

    private int deleteIn(String table, String column, List<String> values) {
        if (values.isEmpty() || !tableExists(table)) {
            return 0;
        }
        String sql = "DELETE FROM " + table + " WHERE " + column + " IN (" + placeholders(values.size()) + ")";
        return jdbc.update(sql, values.toArray());
    }

    private boolean tableExists(String table) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables
                 WHERE table_schema = DATABASE() AND table_name = ?
                """, Integer.class, table);
        return n != null && n > 0;
    }

    private static String placeholders(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }
}
