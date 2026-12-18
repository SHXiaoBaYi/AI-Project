package com.base.admin.robot.order;

import com.base.admin.common.PageResult;
import com.base.admin.service.AiChatService;
import com.base.admin.domain.dto.RobotOrderCollectedUpdateDTO;
import com.base.admin.domain.vo.RobotOrderCollectGroupVO;
import com.base.admin.domain.vo.RobotOrderCollectedPurgeVO;
import com.base.admin.domain.vo.RobotOrderCollectedVO;
import com.base.admin.domain.vo.RobotOrderManualCollectVO;
import com.base.admin.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 发货单、小灵通、ERP 订单助手已经落库的收集记录。
 * 没有收件人、电话、商品和地址的行，以及没有任何订单行的批次，可以一次清掉。
 */
@Service
@RequiredArgsConstructor
public class OrderCollectedAdminService {

    private static final String AGENTS = "'SHIP','COLLECT','ERP'";

    private final JdbcTemplate jdbc;
    private final OrderGroupMentionCollector groupMentionCollector;
    private final AiChatService aiChatService;
    private final OrderTextParser textParser;
    private final OrderCollectGate collectGate;

    public PageResult<RobotOrderCollectedVO> page(String agentCode, String keyword, String openConversationId,
                                                  String addon, int pageNum, int pageSize) {
        int size = Math.min(Math.max(pageSize, 1), 100);
        int offset = Math.max(0, (Math.max(pageNum, 1) - 1) * size);
        List<Object> args = new ArrayList<>();
        String where = baseWhere(agentCode, keyword, openConversationId, addon, args);
        Integer total = jdbc.queryForObject("SELECT COUNT(1) " + fromSql() + where, Integer.class, args.toArray());
        args.add(size);
        args.add(offset);
        List<Map<String, Object>> rows = jdbc.queryForList(
                selectSql() + fromSql() + where + " ORDER BY l.id DESC LIMIT ? OFFSET ?", args.toArray());
        List<RobotOrderCollectedVO> list = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            list.add(fillIdentity(toVo(row), str(row.get("identityText"))));
        }
        return new PageResult<>(total == null ? 0 : total, list);
    }

    @Transactional
    public RobotOrderCollectedPurgeVO purgeEmpty() {
        int lines = jdbc.update("""
                UPDATE robot_order_line
                   SET is_active = 0, status = 'EMPTY', update_time = NOW()
                 WHERE is_active = 1
                   AND TRIM(IFNULL(receiver_name, '')) = ''
                   AND TRIM(IFNULL(receiver_mobile, '')) = ''
                   AND TRIM(IFNULL(product_name, '')) = ''
                   AND TRIM(IFNULL(raw_address, '')) = ''
                   AND TRIM(IFNULL(full_address, '')) = ''
                   AND batch_id IN (
                        SELECT id FROM (
                          SELECT id FROM robot_order_batch
                           WHERE agent_code IN (%s)
                        ) empty_batch
                   )
                """.formatted(AGENTS));
        int batches = jdbc.update("""
                UPDATE robot_order_batch b
                   SET b.is_active = 0, b.status = 'EMPTY', b.update_time = NOW()
                 WHERE b.is_active = 1
                   AND b.agent_code IN (%s)
                   AND NOT EXISTS (
                        SELECT 1 FROM robot_order_line l
                         WHERE l.batch_id = b.id AND l.is_active = 1
                   )
                """.formatted(AGENTS));
        int raws = jdbc.update("""
                UPDATE robot_order_raw r
                  JOIN robot_order_batch b ON b.id = r.batch_id
                   SET r.is_active = 0
                 WHERE r.is_active = 1
                   AND b.agent_code IN (%s)
                   AND NOT EXISTS (
                        SELECT 1 FROM robot_order_line l
                         WHERE l.batch_id = b.id AND l.is_active = 1
                   )
                """.formatted(AGENTS));
        RobotOrderCollectedPurgeVO vo = new RobotOrderCollectedPurgeVO();
        vo.setLineCount(lines);
        vo.setBatchCount(batches);
        vo.setRawCount(raws);
        int n = lines + batches + raws;
        vo.setMessage(n == 0
                ? "没有缺少收件人、商品和地址的收集记录。"
                : "已删除空订单 " + lines + " 条，空批次 " + batches + " 个，空原文 " + raws + " 条。");
        return vo;
    }

    public List<RobotOrderCollectGroupVO> groups() {
        return jdbc.query("""
                SELECT open_conversation_id, IFNULL(title, '') AS title
                  FROM robot_group_profile
                 WHERE is_active = 1
                 ORDER BY title, open_conversation_id
                """, (rs, i) -> {
            RobotOrderCollectGroupVO vo = new RobotOrderCollectGroupVO();
            vo.setOpenConversationId(rs.getString(1));
            String title = rs.getString(2);
            vo.setTitle(StringUtils.hasText(title) ? title.trim() : rs.getString(1));
            return vo;
        });
    }

    /** 与下单群 @小灵通 发送这段文字的收录相同。 */
    public RobotOrderManualCollectVO manualCollect(String openConversationId, String content, String staffId) {
        return manualCollect(openConversationId, content, staffId, null, null);
    }

    public RobotOrderManualCollectVO manualCollect(String openConversationId, String content, String staffId,
                                                   String collectedAt, String collectorName) {
        if (!StringUtils.hasText(openConversationId) || !StringUtils.hasText(content)) {
            throw new BusinessException("请选择群并粘贴订单原文。");
        }
        String cid = openConversationId.trim();
        String text = content.trim();
        String title = jdbc.query("""
                SELECT title FROM robot_group_profile
                 WHERE open_conversation_id = ? AND is_active = 1
                """, rs -> rs.next() ? rs.getString(1) : null, cid);
        if (title == null) {
            throw new BusinessException("这个群还没有建档，机器人进群后再补录。");
        }
        if (OrderAddonIntent.isDoneCommand(text)
                || OrderImportRobotHandler.isTriggerOnly(text)
                || StringUtils.hasText(OrderErpAssistRobotHandler.groupWakeAction(text))) {
            throw new BusinessException("这是群指令，不会当订单收录。");
        }
        boolean change = OrderWindowMerger.isCorrectionMessage(text)
                || OrderWindowMerger.looksLikeCorrection(text);
        if (collectGate != null) {
            collectGate.begin(cid);
        }
        int lines;
        try {
            lines = groupMentionCollector.collectMentionedText(
                    cid, staffId == null ? "" : staffId, text, "manual-" + System.currentTimeMillis(), true,
                    parseCollectedAt(collectedAt), collectorName);
        } finally {
            if (collectGate != null) {
                collectGate.end(cid);
            }
        }
        String groupName = StringUtils.hasText(title) ? title.trim() : cid;
        RobotOrderManualCollectVO vo = new RobotOrderManualCollectVO();
        vo.setLineCount(Math.max(lines, 0));
        if (lines < 0) {
            vo.setMessage("DeepSeek 没有识别出订单，没有收录到「" + groupName + "」。");
        } else if (change) {
            vo.setMessage("已按群内 @ 把改单写入「" + groupName + "」。报单、审单、下载ERP会按修改后的订单生成。");
        } else if (lines > 0) {
            vo.setMessage("已用 DeepSeek 解析后收录到「" + groupName + "」，共 " + lines + " 条订单。下一次报单、审单、下载ERP会带上。");
        } else {
            vo.setMessage("已写入「" + groupName + "」，但没有解析出订单行，请核对原文。");
        }
        return vo;
    }

    /** 后台上传的订单图片，先按发货单截图转成文字，再走和文字补录相同的收录。 */
    public RobotOrderManualCollectVO manualCollectImage(String openConversationId, byte[] image, String mime,
                                                         String extra, String staffId) {
        return manualCollectImage(openConversationId, image, mime, extra, staffId, null, null);
    }

    public RobotOrderManualCollectVO manualCollectImage(String openConversationId, byte[] image, String mime,
                                                         String extra, String staffId, String collectedAt,
                                                         String collectorName) {
        if (image == null || image.length < 32) {
            throw new BusinessException("请上传订单图片。");
        }
        if (image.length > 8_000_000) {
            throw new BusinessException("图片太大，请换一张 8MB 以内的截图。");
        }
        if (collectGate != null) {
            collectGate.begin(openConversationId);
        }
        try {
            String text;
            try {
                text = aiChatService.transcribeOrderImage(image, StringUtils.hasText(mime) ? mime : "image/jpeg");
            } catch (Exception ex) {
                throw new BusinessException("图片没有识别出订单内容。");
            }
            if (!StringUtils.hasText(text)) {
                throw new BusinessException("图片没有识别出订单内容。");
            }
            if (StringUtils.hasText(extra)) {
                text = text.trim() + "\n" + extra.trim();
            }
            return manualCollect(openConversationId, text, staffId, collectedAt, collectorName);
        } finally {
            if (collectGate != null) {
                collectGate.end(openConversationId);
            }
        }
    }

    @Transactional
    public void updateLine(long id, RobotOrderCollectedUpdateDTO dto) {
        List<Map<String, Object>> found = jdbc.queryForList("""
                SELECT l.open_conversation_id AS cid, l.source_msg_id AS msgId, l.staff_id AS staffId,
                       l.sender_name AS senderName, l.sender_mobile AS senderMobile,
                       l.receiver_name AS receiverName, l.receiver_mobile AS receiverMobile,
                       CASE WHEN TRIM(IFNULL(l.full_address, '')) <> '' THEN l.full_address ELSE l.raw_address END AS address,
                       l.product_name AS productName, l.quantity, l.salesperson,
                       l.member_name AS memberName, l.member_mobile AS memberMobile, l.remark
                  FROM robot_order_line l
                  JOIN robot_order_batch b ON b.id = l.batch_id
                 WHERE l.id = ? AND l.is_active = 1
                   AND b.agent_code IN (%s)
                """.formatted(AGENTS), id);
        if (found.isEmpty()) {
            throw new BusinessException("这条收集记录不在了。");
        }
        Map<String, Object> row = found.get(0);
        OrderCollectedTextRewriter.Snapshot before = snapshot(row);
        OrderCollectedTextRewriter.Snapshot after = edited(before, dto);
        if (!StringUtils.hasText(after.receiverName()) && !StringUtils.hasText(after.receiverMobile())) {
            throw new BusinessException("请填写收货人或收货电话。");
        }
        if (!StringUtils.hasText(after.productName())) {
            throw new BusinessException("请填写商品。");
        }
        BigDecimal quantity = parseQuantity(after.quantity());
        String lineKey = truncate(after.receiverName() + "|" + after.receiverMobile() + "|" + after.productName(), 190);
        try {
            jdbc.update("""
                    UPDATE robot_order_line
                       SET sender_name = ?, sender_mobile = ?, receiver_name = ?, receiver_mobile = ?,
                           raw_address = ?, full_address = ?, product_name = ?, quantity = ?,
                           salesperson = ?, member_name = ?, member_mobile = ?, remark = ?,
                           line_key = ?, update_time = NOW()
                     WHERE id = ? AND is_active = 1
                    """,
                    after.senderName(), after.senderMobile(), after.receiverName(), after.receiverMobile(),
                    after.address(), after.address(), after.productName(), quantity,
                    after.salesperson(), after.memberName(), after.memberMobile(), after.remark(),
                    lineKey, id);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException("同一条消息里已经有相同的收货人和商品。");
        }
        String cid = str(row.get("cid"));
        String msgId = str(row.get("msgId"));
        if (StringUtils.hasText(msgId) && sharedChanged(before, after)) {
            jdbc.update("""
                    UPDATE robot_order_line
                       SET sender_name = ?, sender_mobile = ?, salesperson = ?,
                           member_name = ?, member_mobile = ?, update_time = NOW()
                     WHERE is_active = 1 AND open_conversation_id = ? AND source_msg_id = ? AND id <> ?
                    """,
                    after.senderName(), after.senderMobile(), after.salesperson(),
                    after.memberName(), after.memberMobile(), cid, msgId, id);
        }
        rewriteStoredText(cid, before, after);
        if (StringUtils.hasText(dto.getCollectedAt()) || StringUtils.hasText(dto.getCollectorName())) {
            if (!StringUtils.hasText(msgId)) {
                msgId = "manual-edit-" + id;
                jdbc.update("""
                        UPDATE robot_order_line SET source_msg_id = ? WHERE id = ? AND is_active = 1
                        """, msgId, id);
            }
            String raw = jdbc.query("""
                    SELECT content FROM robot_order_raw
                     WHERE batch_id = (SELECT batch_id FROM robot_order_line WHERE id = ?)
                       AND is_active = 1
                     ORDER BY id DESC LIMIT 1
                    """, rs -> rs.next() ? rs.getString(1) : "", id);
            groupMentionCollector.alignCollected(cid, str(row.get("staffId")), msgId,
                    StringUtils.hasText(raw) ? raw : "",
                    parseCollectedAt(dto.getCollectedAt()), dto.getCollectorName());
        }
    }

    @Transactional
    public void deleteLine(long id) {
        List<Map<String, Object>> found = jdbc.queryForList("""
                SELECT l.batch_id AS batchId
                  FROM robot_order_line l
                  JOIN robot_order_batch b ON b.id = l.batch_id
                 WHERE l.id = ? AND l.is_active = 1
                   AND b.agent_code IN (%s)
                """.formatted(AGENTS), id);
        if (found.isEmpty()) {
            return;
        }
        Object batchId = found.get(0).get("batchId");
        jdbc.update("""
                UPDATE robot_order_line
                   SET is_active = 0, status = 'DELETED', update_time = NOW()
                 WHERE id = ? AND is_active = 1
                """, id);
        Integer left = jdbc.queryForObject("""
                SELECT COUNT(1) FROM robot_order_line WHERE batch_id = ? AND is_active = 1
                """, Integer.class, batchId);
        if (left != null && left == 0) {
            jdbc.update("""
                    UPDATE robot_order_batch
                       SET is_active = 0, status = 'DELETED', update_time = NOW()
                     WHERE id = ? AND is_active = 1
                    """, batchId);
            jdbc.update("UPDATE robot_order_raw SET is_active = 0 WHERE batch_id = ? AND is_active = 1", batchId);
        }
    }

    private static String selectSql() {
        return """
                SELECT l.id,
                       b.agent_code AS agentCode,
                       COALESCE(
                         NULLIF(TRIM(gm.sender_nick), ''),
                         NULLIF(TRIM(um.sender_nick), ''),
                         NULLIF(TRIM(ding.display_name), ''),
                         NULLIF(TRIM(su2.nickname), ''),
                         NULLIF(TRIM(su2.username), ''),
                         NULLIF(TRIM(l.staff_id), '')
                       ) AS chatName,
                       CASE
                         WHEN b.conversation_type = '2'
                           THEN IFNULL(NULLIF(TRIM(gp.title), ''), '群聊')
                         ELSE '单聊'
                       END AS chatPlace,
                       l.sender_name AS senderName,
                       l.sender_mobile AS senderMobile,
                       l.receiver_name AS receiverName,
                       l.receiver_mobile AS receiverMobile,
                       CASE WHEN TRIM(IFNULL(l.full_address, '')) <> '' THEN l.full_address ELSE l.raw_address END AS address,
                       l.product_name AS productName,
                       l.quantity,
                       l.salesperson,
                       l.member_name AS memberName,
                       l.member_mobile AS memberMobile,
                       CASE
                         WHEN TRIM(IFNULL(l.salesperson, '')) = ''
                          AND TRIM(IFNULL(l.member_name, '')) = ''
                          AND TRIM(IFNULL(l.member_mobile, '')) = ''
                         THEN IFNULL(l.normalized_text, '')
                         ELSE ''
                       END AS identityText,
                       l.remark,
                       l.biz_date AS bizDate,
                       l.period_code AS periodCode,
                       l.staff_id AS staffId,
                       CASE WHEN """ + OrderAddonIntent.sqlIsAddon("IFNULL(r.content, '')") + """
                         THEN 1 ELSE 0 END AS addon,
                       LEFT(IFNULL(r.content, ''), 180) AS content,
                       DATE_FORMAT(l.create_time, '%Y-%m-%d %H:%i:%s') AS createTime
                """;
    }

    private static String fromSql() {
        return """
                 FROM robot_order_line l
                 JOIN robot_order_batch b ON b.id = l.batch_id AND b.is_active = 1
                 LEFT JOIN robot_order_raw r ON r.id = (
                      SELECT MAX(x.id) FROM robot_order_raw x
                       WHERE x.batch_id = l.batch_id AND x.is_active = 1
                 )
                 LEFT JOIN robot_order_group_msg gm
                   ON gm.is_active = 1
                  AND gm.open_conversation_id = l.open_conversation_id
                  AND gm.msg_id = l.source_msg_id
                  AND l.source_msg_id <> ''
                 LEFT JOIN robot_order_unmentioned um
                   ON um.is_active = 1
                  AND um.open_conversation_id = l.open_conversation_id
                  AND um.msg_id = l.source_msg_id
                  AND l.source_msg_id <> ''
                 LEFT JOIN (
                      SELECT d.dingtalk_user_id,
                             MAX(COALESCE(NULLIF(TRIM(u.nickname), ''), NULLIF(TRIM(u.username), ''))) AS display_name
                        FROM hr_user_dingtalk d
                        JOIN sys_user u ON u.user_id = d.user_id AND u.is_active = 1
                       WHERE d.is_active = 1 AND d.dingtalk_user_id <> ''
                       GROUP BY d.dingtalk_user_id
                 ) ding ON ding.dingtalk_user_id = l.staff_id AND l.staff_id <> ''
                 LEFT JOIN sys_user su2
                   ON su2.is_active = 1
                  AND ding.display_name IS NULL
                  AND l.staff_id REGEXP '^[0-9]{1,9}$'
                  AND su2.user_id = CAST(l.staff_id AS UNSIGNED)
                 LEFT JOIN robot_group_profile gp
                   ON gp.is_active = 1 AND gp.open_conversation_id = l.open_conversation_id
                 WHERE l.is_active = 1
                   AND b.agent_code IN (%s)
                """.formatted(AGENTS);
    }

    private static String baseWhere(String agentCode, String keyword, String openConversationId, String addon,
                                    List<Object> args) {
        StringBuilder where = new StringBuilder();
        String agent = normalizeAgent(agentCode);
        if (StringUtils.hasText(agent)) {
            where.append(" AND b.agent_code = ? ");
            args.add(agent);
        }
        if (StringUtils.hasText(openConversationId)) {
            where.append(" AND l.open_conversation_id = ? ");
            args.add(openConversationId.trim());
        }
        if ("1".equals(addon)) {
            where.append(" AND ").append(OrderAddonIntent.sqlIsAddon("IFNULL(r.content, '')")).append(' ');
        } else if ("0".equals(addon)) {
            where.append(" AND NOT ").append(OrderAddonIntent.sqlIsAddon("IFNULL(r.content, '')")).append(' ');
        }
        if (StringUtils.hasText(keyword)) {
            String like = "%" + keyword.trim() + "%";
            where.append("""
                     AND (
                       l.sender_name LIKE ? OR l.sender_mobile LIKE ?
                       OR l.receiver_name LIKE ? OR l.receiver_mobile LIKE ?
                       OR l.product_name LIKE ? OR l.raw_address LIKE ? OR l.full_address LIKE ?
                       OR l.salesperson LIKE ? OR l.member_name LIKE ? OR IFNULL(r.content, '') LIKE ?
                       OR IFNULL(gm.sender_nick, '') LIKE ? OR IFNULL(um.sender_nick, '') LIKE ?
                       OR IFNULL(gp.title, '') LIKE ? OR IFNULL(ding.display_name, '') LIKE ?
                       OR IFNULL(su2.nickname, '') LIKE ? OR IFNULL(su2.username, '') LIKE ?
                     )
                    """);
            for (int i = 0; i < 16; i++) {
                args.add(like);
            }
        }
        return where.toString();
    }

    private static java.time.LocalDateTime parseCollectedAt(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String text = raw.trim().replace('T', ' ');
        if (text.length() == 16) {
            text = text + ":00";
        }
        try {
            return java.time.LocalDateTime.parse(text, java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        } catch (Exception ex) {
            throw new BusinessException("收录时间请写成 2026-12-17 18:06:00");
        }
    }

    static String normalizeAgent(String agentCode) {
        if (!StringUtils.hasText(agentCode)) {
            return "";
        }
        String code = agentCode.trim().toUpperCase();
        return switch (code) {
            case "SHIP", "COLLECT", "ERP" -> code;
            default -> "";
        };
    }

    private static RobotOrderCollectedVO toVo(Map<String, Object> row) {
        RobotOrderCollectedVO vo = new RobotOrderCollectedVO();
        vo.setId(longVal(row.get("id")));
        String code = str(row.get("agentCode"));
        vo.setAgentCode(code);
        vo.setAgentName(agentName(code));
        vo.setChatName(str(row.get("chatName")));
        vo.setChatPlace(str(row.get("chatPlace")));
        vo.setSenderName(str(row.get("senderName")));
        vo.setSenderMobile(str(row.get("senderMobile")));
        vo.setReceiverName(str(row.get("receiverName")));
        vo.setReceiverMobile(str(row.get("receiverMobile")));
        vo.setAddress(str(row.get("address")));
        vo.setProductName(str(row.get("productName")));
        vo.setQuantity(decimal(row.get("quantity")));
        vo.setSalesperson(str(row.get("salesperson")));
        vo.setMemberName(str(row.get("memberName")));
        vo.setMemberMobile(str(row.get("memberMobile")));
        vo.setRemark(str(row.get("remark")));
        vo.setBizDate(str(row.get("bizDate")));
        vo.setPeriodCode(str(row.get("periodCode")));
        vo.setStaffId(str(row.get("staffId")));
        vo.setAddon(flag(row.get("addon")));
        vo.setContent(str(row.get("content")));
        vo.setCreateTime(str(row.get("createTime")));
        return vo;
    }

    /** 旧数据只把营业员和积分到写在原文末尾。列表展示时从原文补上，新数据已经写在行上。 */
    private RobotOrderCollectedVO fillIdentity(RobotOrderCollectedVO vo, String text) {
        if (vo == null || textParser == null || !StringUtils.hasText(text)) {
            return vo;
        }
        boolean toldSales = text.contains("营业员") || text.contains("销售员") || text.contains("销售：")
                || text.contains("销售:");
        boolean toldMember = text.contains("积分") || text.contains("新办会员") || text.contains("扣款")
                || text.contains("款扣");
        if (!toldSales && !toldMember) {
            return vo;
        }
        OrderBatch parsed = textParser.parse(text);
        if (toldSales && !StringUtils.hasText(vo.getSalesperson())) {
            vo.setSalesperson(parsed.getSalesperson());
        }
        if (toldMember && !StringUtils.hasText(vo.getMemberName())) {
            vo.setMemberName(parsed.getMemberName());
        }
        if (toldMember && !StringUtils.hasText(vo.getMemberMobile())) {
            vo.setMemberMobile(parsed.getMemberMobile());
        }
        return vo;
    }

    private static String agentName(String code) {
        return switch (code) {
            case "SHIP" -> "发货单机器人";
            case "COLLECT" -> "小灵通";
            case "ERP" -> "ERP订单助手";
            default -> code;
        };
    }

    private void rewriteStoredText(String cid, OrderCollectedTextRewriter.Snapshot before,
                                   OrderCollectedTextRewriter.Snapshot after) {
        if (!StringUtils.hasText(cid)) {
            return;
        }
        String needle = before.receiverMobile() == null ? "" : before.receiverMobile().replaceAll("\\D", "");
        if (needle.length() < 7) {
            needle = before.receiverName() == null ? "" : before.receiverName().trim();
        }
        if (needle.length() < 2) {
            return;
        }
        String like = "%" + needle + "%";
        rewriteColumn("robot_order_inbox", true, cid, like, before, after);
        rewriteColumn("robot_order_group_msg", true, cid, like, before, after);
        rewriteColumn("robot_order_raw", true, cid, like, before, after);
        rewriteColumn("robot_message_log", false, cid, like, before, after);
    }

    private void rewriteColumn(String table, boolean activeOnly, String cid, String like,
                               OrderCollectedTextRewriter.Snapshot before,
                               OrderCollectedTextRewriter.Snapshot after) {
        String where = activeOnly ? " AND is_active = 1 " : "";
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, content FROM " + table
                        + " WHERE open_conversation_id = ? " + where + " AND content LIKE ? ORDER BY id DESC LIMIT 30",
                cid, like);
        for (Map<String, Object> row : rows) {
            String content = str(row.get("content"));
            String rewritten = OrderCollectedTextRewriter.rewrite(content, before, after);
            if (rewritten.equals(content)) {
                continue;
            }
            if ("robot_message_log".equals(table) && rewritten.length() > 2000) {
                continue;
            }
            jdbc.update("UPDATE " + table + " SET content = ? WHERE id = ?", rewritten, row.get("id"));
        }
    }

    private static OrderCollectedTextRewriter.Snapshot snapshot(Map<String, Object> row) {
        return new OrderCollectedTextRewriter.Snapshot(
                str(row.get("senderName")), str(row.get("senderMobile")),
                str(row.get("receiverName")), str(row.get("receiverMobile")),
                str(row.get("address")), str(row.get("productName")),
                str(row.get("quantity")), str(row.get("salesperson")),
                str(row.get("memberName")), str(row.get("memberMobile")),
                str(row.get("remark")));
    }

    private static OrderCollectedTextRewriter.Snapshot edited(OrderCollectedTextRewriter.Snapshot before,
                                                              RobotOrderCollectedUpdateDTO dto) {
        return new OrderCollectedTextRewriter.Snapshot(
                pick(dto.getSenderName(), before.senderName()),
                pick(dto.getSenderMobile(), before.senderMobile()),
                pick(dto.getReceiverName(), before.receiverName()),
                pick(dto.getReceiverMobile(), before.receiverMobile()),
                pick(dto.getAddress(), before.address()),
                pick(dto.getProductName(), before.productName()),
                dto.getQuantity() == null ? before.quantity() : dto.getQuantity().stripTrailingZeros().toPlainString(),
                pick(dto.getSalesperson(), before.salesperson()),
                pick(dto.getMemberName(), before.memberName()),
                pick(dto.getMemberMobile(), before.memberMobile()),
                pick(dto.getRemark(), before.remark()));
    }

    private static boolean sharedChanged(OrderCollectedTextRewriter.Snapshot before,
                                         OrderCollectedTextRewriter.Snapshot after) {
        return !before.senderName().equals(after.senderName())
                || !before.senderMobile().equals(after.senderMobile())
                || !before.salesperson().equals(after.salesperson())
                || !before.memberName().equals(after.memberName())
                || !before.memberMobile().equals(after.memberMobile());
    }

    private static String pick(String incoming, String previous) {
        return incoming == null ? previous : incoming.trim();
    }

    private static BigDecimal parseQuantity(String quantity) {
        if (!StringUtils.hasText(quantity)) {
            return BigDecimal.ONE;
        }
        try {
            return new BigDecimal(quantity.trim());
        } catch (NumberFormatException ex) {
            return BigDecimal.ONE;
        }
    }

    private static String truncate(String text, int max) {
        String value = text == null ? "" : text.trim();
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static boolean flag(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.intValue() == 1;
        }
        return "1".equals(str(value));
    }

    private static Long longVal(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return null;
    }

    private static BigDecimal decimal(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        return null;
    }
}
