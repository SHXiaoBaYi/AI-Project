package com.base.admin.robot.order;

import com.base.admin.config.OrderImportConfigDefaults;
import com.base.admin.domain.dto.RobotOrderImportHintDTO;
import com.base.admin.domain.dto.RobotOrderImportRuleDTO;
import com.base.admin.domain.dto.RobotOrderTradePeriodDTO;
import com.base.admin.domain.vo.RobotOrderImportRuleVO;
import com.base.admin.domain.vo.RobotOrderImportSettingsVO;
import com.base.admin.domain.vo.RobotOrderTradePeriodVO;
import com.base.admin.exception.BusinessException;
import com.base.admin.util.SecurityUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderImportConfigService {

    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private final JdbcTemplate jdbc;

    public RobotOrderImportSettingsVO getSettings() {
        ensureGlobal();
        ensureDefaultRule();
        RobotOrderImportSettingsVO vo = new RobotOrderImportSettingsVO();
        List<RobotOrderImportRuleVO> rules = listRules();
        vo.setResultHint(resolveResultHint());
        vo.setRules(rules);
        List<RobotOrderTradePeriodVO> periods = new ArrayList<>();
        for (RobotOrderImportRuleVO rule : rules) {
            if (rule.getPeriods() != null) {
                periods.addAll(rule.getPeriods());
            }
        }
        vo.setPeriods(periods);
        return vo;
    }

    /** 没有指定规则时，用排序最靠前的启用规则。单测无库时返回空。 */
    public List<RobotOrderTradePeriodVO> listPeriods() {
        try {
            Long ruleId = firstEnabledRuleId();
            if (ruleId == null) {
                return new ArrayList<>();
            }
            return listPeriods(ruleId);
        } catch (Exception ex) {
            log.debug("load trade periods failed: {}", ex.getMessage());
            return new ArrayList<>();
        }
    }

    public List<RobotOrderTradePeriodVO> listPeriods(Long ruleId) {
        if (ruleId == null) {
            return new ArrayList<>();
        }
        ensureRulePeriods(ruleId);
        try {
            return jdbc.query("""
                    SELECT id, rule_id, period_code, start_time, end_time, enabled, sort_order
                      FROM robot_order_trade_period
                     WHERE is_active = 1 AND rule_id = ?
                     ORDER BY sort_order ASC, id ASC
                    """, (rs, i) -> mapPeriod(rs), ruleId);
        } catch (Exception ex) {
            log.debug("load trade periods failed rule={}: {}", ruleId, ex.getMessage());
            return new ArrayList<>();
        }
    }

    /** 群标题命中关键字最长的启用规则。对不上群时用排序最靠前的启用规则。 */
    public Long matchRuleId(String conversationId) {
        try {
            String title = "";
            if (StringUtils.hasText(conversationId)) {
                title = jdbc.query("""
                        SELECT title FROM robot_group_profile
                         WHERE open_conversation_id = ? AND is_active = 1
                        """, rs -> rs.next() ? rs.getString(1) : "", conversationId.trim());
            }
            Long bestId = null;
            int bestLen = -1;
            for (RobotOrderImportRuleVO rule : listRules()) {
                if (rule.getEnabled() == null || rule.getEnabled() != 1 || rule.getId() == null) {
                    continue;
                }
                String keyword = rule.getGroupTitleKeyword() == null ? "" : rule.getGroupTitleKeyword().trim();
                if (!StringUtils.hasText(title) || !StringUtils.hasText(keyword) || !title.contains(keyword)) {
                    continue;
                }
                if (keyword.length() > bestLen) {
                    bestLen = keyword.length();
                    bestId = rule.getId();
                }
            }
            return bestId != null ? bestId : firstEnabledRuleId();
        } catch (Exception ex) {
            log.debug("match order rule failed: {}", ex.getMessage());
            return null;
        }
    }

    /** 本群命中规则的导单结果提示。规则没写时用全局默认。 */
    public String resolveResultHint(String conversationId) {
        Long ruleId = matchRuleId(conversationId);
        if (ruleId == null) {
            return resolveResultHint();
        }
        try {
            String hint = jdbc.query("""
                    SELECT result_hint FROM robot_order_import_rule
                     WHERE id = ? AND is_active = 1
                    """, rs -> rs.next() ? rs.getString(1) : null, ruleId);
            if (StringUtils.hasText(hint)) {
                return hint.trim();
            }
        } catch (Exception ex) {
            log.debug("load rule hint failed: {}", ex.getMessage());
        }
        return resolveResultHint();
    }

    private static RobotOrderTradePeriodVO mapPeriod(java.sql.ResultSet rs) throws java.sql.SQLException {
        RobotOrderTradePeriodVO vo = new RobotOrderTradePeriodVO();
        vo.setId(rs.getLong("id"));
        vo.setRuleId(rs.getLong("rule_id"));
        vo.setPeriodCode(rs.getString("period_code"));
        vo.setStartTime(rs.getString("start_time"));
        vo.setEndTime(rs.getString("end_time"));
        vo.setEnabled(rs.getInt("enabled"));
        vo.setSortOrder(rs.getInt("sort_order"));
        return vo;
    }

    /** 该规则还没有时间段时写入默认 B/A（14:00–20:00 / 20:00–次日14:00）。 */
    private void ensureRulePeriods(Long ruleId) {
        if (ruleId == null) {
            return;
        }
        try {
            Integer cnt = jdbc.queryForObject(
                    "SELECT COUNT(1) FROM robot_order_trade_period WHERE is_active = 1 AND rule_id = ?",
                    Integer.class, ruleId);
            if (cnt != null && cnt > 0) {
                return;
            }
            jdbc.update("""
                    INSERT INTO robot_order_trade_period
                      (rule_id, period_code, start_time, end_time, enabled, sort_order, create_by, update_by, is_active)
                    VALUES
                      (?, 'B', '14:00', '20:00', 1, 10, 'system', 'system', 1),
                      (?, 'A', '20:00', '14:00', 1, 20, 'system', 'system', 1)
                    """, ruleId, ruleId);
        } catch (Exception ex) {
            log.debug("ensure rule trade periods skipped: {}", ex.getMessage());
        }
    }

    public Long createPeriod(RobotOrderTradePeriodDTO dto) {
        requireRule(dto.getRuleId());
        String code = normalizePeriodCode(dto.getPeriodCode());
        assertPeriodCodeFree(dto.getRuleId(), code, null);
        String start = normalizeTime(dto.getStartTime());
        String end = normalizeTime(dto.getEndTime());
        assertPeriodRange(start, end);
        int sort = dto.getSortOrder() == null ? nextPeriodSort(dto.getRuleId()) : dto.getSortOrder();
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO robot_order_trade_period
                      (rule_id, period_code, start_time, end_time, enabled, sort_order, create_by, update_by, is_active)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, dto.getRuleId());
            ps.setString(2, code);
            ps.setString(3, start);
            ps.setString(4, end);
            ps.setInt(5, onOff(dto.getEnabled()));
            ps.setInt(6, sort);
            String user = currentUser();
            ps.setString(7, user);
            ps.setString(8, user);
            return ps;
        }, keys);
        Number id = keys.getKey();
        return id == null ? null : id.longValue();
    }

    public void updatePeriod(Long id, RobotOrderTradePeriodDTO dto) {
        Long ruleId = requirePeriod(id);
        String code = normalizePeriodCode(dto.getPeriodCode());
        assertPeriodCodeFree(ruleId, code, id);
        String start = normalizeTime(dto.getStartTime());
        String end = normalizeTime(dto.getEndTime());
        assertPeriodRange(start, end);
        int sort = dto.getSortOrder() == null ? 0 : dto.getSortOrder();
        jdbc.update("""
                UPDATE robot_order_trade_period
                   SET period_code = ?, start_time = ?, end_time = ?, enabled = ?, sort_order = ?, update_by = ?
                 WHERE id = ? AND is_active = 1
                """, code, start, end, onOff(dto.getEnabled()), sort, currentUser(), id);
    }

    public void deletePeriod(Long id) {
        Long ruleId = requirePeriod(id);
        Integer left = jdbc.queryForObject("""
                SELECT COUNT(1) FROM robot_order_trade_period
                 WHERE is_active = 1 AND rule_id = ? AND id <> ?
                """, Integer.class, ruleId, id);
        if (left == null || left == 0) {
            throw new BusinessException("至少保留一个交易单号时间段");
        }
        jdbc.update("""
                UPDATE robot_order_trade_period
                   SET is_active = 0, update_by = ?
                 WHERE id = ? AND is_active = 1
                """, currentUser(), id);
    }

    private Long requirePeriod(Long id) {
        Long ruleId = jdbc.query("""
                SELECT rule_id FROM robot_order_trade_period WHERE id = ? AND is_active = 1
                """, rs -> rs.next() ? rs.getLong(1) : null, id);
        if (ruleId == null || ruleId == 0) {
            throw new BusinessException("时间段不存在");
        }
        return ruleId;
    }

    private void assertPeriodCodeFree(Long ruleId, String code, Long exceptId) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(1) FROM robot_order_trade_period
                 WHERE is_active = 1 AND rule_id = ? AND period_code = ? AND id <> ?
                """, Integer.class, ruleId, code, exceptId == null ? -1L : exceptId);
        if (n != null && n > 0) {
            throw new BusinessException("这个规则里已经有时间段 " + code);
        }
    }

    private int nextPeriodSort(Long ruleId) {
        Integer max = jdbc.queryForObject(
                "SELECT COALESCE(MAX(sort_order), 0) FROM robot_order_trade_period WHERE is_active = 1 AND rule_id = ?",
                Integer.class, ruleId);
        return (max == null ? 0 : max) + 10;
    }

    private static String normalizePeriodCode(String raw) {
        String code = StringUtils.hasText(raw) ? raw.trim().toUpperCase() : "";
        if (!code.matches("^[A-Z0-9]{1,8}$")) {
            throw new BusinessException("时间段代号为 1-8 位字母或数字");
        }
        return code;
    }

    private static void assertPeriodRange(String start, String end) {
        if (start.equals(end)) {
            throw new BusinessException("开始时刻和结束时刻不能相同");
        }
    }

    public void saveHint(RobotOrderImportHintDTO dto) {
        ensureGlobal();
        String hint = dto.getResultHint().trim();
        if (hint.length() > 1000) {
            hint = hint.substring(0, 1000);
        }
        jdbc.update("""
                UPDATE robot_order_import_config
                   SET result_hint = ?, update_by = ?
                 WHERE id = 1 AND is_active = 1
                """, hint, currentUser());
    }

    public List<RobotOrderImportRuleVO> listRules() {
        ensureDefaultRule();
        List<RobotOrderImportRuleVO> rules = jdbc.query("""
                SELECT id, rule_name, group_title_keyword, collect_time, enabled, unify_change_enabled,
                       result_hint, sort_order, last_run_at, last_run_msg
                  FROM robot_order_import_rule
                 WHERE is_active = 1
                 ORDER BY sort_order ASC, id ASC
                """, (rs, i) -> {
            RobotOrderImportRuleVO vo = new RobotOrderImportRuleVO();
            vo.setId(rs.getLong("id"));
            vo.setRuleName(rs.getString("rule_name"));
            vo.setGroupTitleKeyword(rs.getString("group_title_keyword"));
            vo.setCollectTime(rs.getString("collect_time"));
            vo.setEnabled(rs.getInt("enabled"));
            vo.setUnifyChangeEnabled(rs.getInt("unify_change_enabled"));
            vo.setResultHint(rs.getString("result_hint") == null ? "" : rs.getString("result_hint"));
            vo.setSortOrder(rs.getInt("sort_order"));
            Timestamp last = rs.getTimestamp("last_run_at");
            vo.setLastRunAt(last == null ? "" : last.toLocalDateTime().format(DT));
            vo.setLastRunMsg(rs.getString("last_run_msg") == null ? "" : rs.getString("last_run_msg"));
            return vo;
        });
        for (RobotOrderImportRuleVO rule : rules) {
            rule.setPeriods(listPeriods(rule.getId()));
        }
        return rules;
    }

    public Long createRule(RobotOrderImportRuleDTO dto) {
        String keyword = normalizeKeyword(dto.getGroupTitleKeyword());
        String time = normalizeTime(dto.getCollectTime());
        String name = StringUtils.hasText(dto.getRuleName()) ? dto.getRuleName().trim() : (keyword + "@" + time);
        if (name.length() > 100) {
            name = name.substring(0, 100);
        }
        int sort = dto.getSortOrder() == null ? nextSort() : dto.getSortOrder();
        KeyHolder keys = new GeneratedKeyHolder();
        String finalName = name;
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO robot_order_import_rule
                      (rule_name, group_title_keyword, collect_time, enabled, unify_change_enabled,
                       result_hint, sort_order, create_by, update_by, is_active)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, finalName);
            ps.setString(2, keyword);
            ps.setString(3, time);
            ps.setInt(4, onOff(dto.getEnabled()));
            ps.setInt(5, onOff(dto.getUnifyChangeEnabled()));
            ps.setString(6, hintOf(dto));
            ps.setInt(7, sort);
            String user = currentUser();
            ps.setString(8, user);
            ps.setString(9, user);
            return ps;
        }, keys);
        Number id = keys.getKey();
        Long ruleId = id == null ? null : id.longValue();
        ensureRulePeriods(ruleId);
        return ruleId;
    }

    public void updateRule(Long id, RobotOrderImportRuleDTO dto) {
        requireRule(id);
        String keyword = normalizeKeyword(dto.getGroupTitleKeyword());
        String time = normalizeTime(dto.getCollectTime());
        String name = StringUtils.hasText(dto.getRuleName()) ? dto.getRuleName().trim() : (keyword + "@" + time);
        if (name.length() > 100) {
            name = name.substring(0, 100);
        }
        int sort = dto.getSortOrder() == null ? 0 : dto.getSortOrder();
        jdbc.update("""
                UPDATE robot_order_import_rule
                   SET rule_name = ?, group_title_keyword = ?, collect_time = ?,
                       enabled = ?, unify_change_enabled = ?, result_hint = ?, sort_order = ?, update_by = ?
                 WHERE id = ? AND is_active = 1
                """, name, keyword, time, onOff(dto.getEnabled()), onOff(dto.getUnifyChangeEnabled()),
                hintOf(dto), sort, currentUser(), id);
    }

    public void deleteRule(Long id) {
        requireRule(id);
        Integer enabledCount = jdbc.queryForObject("""
                SELECT COUNT(1) FROM robot_order_import_rule
                 WHERE is_active = 1 AND id <> ?
                """, Integer.class, id);
        if (enabledCount == null || enabledCount == 0) {
            throw new BusinessException("至少保留一条导单汇总规则");
        }
        jdbc.update("""
                UPDATE robot_order_import_rule
                   SET is_active = 0, update_by = ?
                 WHERE id = ? AND is_active = 1
                """, currentUser(), id);
        jdbc.update("""
                UPDATE robot_order_trade_period
                   SET is_active = 0, update_by = ?
                 WHERE rule_id = ? AND is_active = 1
                """, currentUser(), id);
    }

    /** 导单结果摘要用提示。 */
    public String resolveResultHint() {
        try {
            ensureGlobal();
            String hint = jdbc.query("""
                    SELECT result_hint FROM robot_order_import_config
                     WHERE id = 1 AND is_active = 1
                    """, rs -> rs.next() ? rs.getString(1) : null);
            if (StringUtils.hasText(hint)) {
                return hint.trim();
            }
        } catch (Exception ex) {
            log.debug("load order import hint failed: {}", ex.getMessage());
        }
        return OrderImportConfigDefaults.RESULT_HINT;
    }

    /** 当前时刻应触发的启用规则（HH:mm 精确匹配，且当日未跑过）。 */
    public List<RobotOrderImportRuleVO> listDueRules(LocalTime now) {
        String hm = now.format(HM);
        String today = LocalDate.now().toString();
        List<RobotOrderImportRuleVO> all = listRules();
        List<RobotOrderImportRuleVO> due = new ArrayList<>();
        for (RobotOrderImportRuleVO rule : all) {
            if (rule.getEnabled() == null || rule.getEnabled() != 1) {
                continue;
            }
            if (!hm.equals(normalizeTime(rule.getCollectTime()))) {
                continue;
            }
            String lastDay = jdbc.query("""
                    SELECT last_run_day FROM robot_order_import_rule WHERE id = ? AND is_active = 1
                    """, rs -> rs.next() ? rs.getString(1) : null, rule.getId());
            if (today.equals(lastDay)) {
                continue;
            }
            due.add(rule);
        }
        return due;
    }

    public List<Map<String, Object>> listMatchedGroups(String keyword) {
        String kw = normalizeKeyword(keyword);
        try {
            return jdbc.queryForList("""
                    SELECT open_conversation_id, title
                      FROM robot_group_profile
                     WHERE is_active = 1 AND enabled = 1
                       AND title LIKE CONCAT('%', ?, '%')
                    """, kw);
        } catch (Exception ex) {
            log.warn("list order groups failed: {}", ex.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * 下载 ERP 选群：群名要命中某条启用导单规则的关键字，并且已经有订单正文。
     * 没有写关键字的规则不参与匹配。一条规则都没写关键字时，仍按群名含「下单」列出。
     */
    public List<Map<String, Object>> listRuleMatchedGroupsWithMessages() {
        List<String> keywords = new ArrayList<>();
        try {
            for (RobotOrderImportRuleVO rule : listRules()) {
                if (rule.getEnabled() == null || rule.getEnabled() != 1
                        || !StringUtils.hasText(rule.getGroupTitleKeyword())) {
                    continue;
                }
                keywords.add(rule.getGroupTitleKeyword().trim());
            }
        } catch (Exception ex) {
            log.warn("list rule keywords failed: {}", ex.getMessage());
            return listMatchedGroupsWithMessages("下单");
        }
        if (keywords.isEmpty()) {
            return listMatchedGroupsWithMessages("下单");
        }
        List<Map<String, Object>> matched = new ArrayList<>();
        for (Map<String, Object> group : listGroupsWithMessages()) {
            Object title = group.get("title");
            if (matchesImportRule(title == null ? "" : String.valueOf(title), keywords)) {
                matched.add(group);
            }
        }
        return matched;
    }

    static boolean matchesImportRule(String title, List<String> keywords) {
        if (!StringUtils.hasText(title) || keywords == null) {
            return false;
        }
        for (String keyword : keywords) {
            if (StringUtils.hasText(keyword) && title.contains(keyword.trim())) {
                return true;
            }
        }
        return false;
    }

    private List<Map<String, Object>> listGroupsWithMessages() {
        try {
            return jdbc.queryForList("""
                    SELECT p.open_conversation_id, p.title
                      FROM robot_group_profile p
                     WHERE p.is_active = 1 AND p.enabled = 1
                       AND (
                            EXISTS (
                                SELECT 1 FROM robot_order_inbox i
                                 WHERE i.open_conversation_id = p.open_conversation_id
                                   AND i.is_active = 1
                                   AND i.content IS NOT NULL
                                   AND CHAR_LENGTH(TRIM(i.content)) > 0
                            )
                            OR EXISTS (
                                SELECT 1 FROM robot_order_group_msg m
                                 WHERE m.open_conversation_id = p.open_conversation_id
                                   AND m.is_active = 1
                                   AND m.content IS NOT NULL
                                   AND CHAR_LENGTH(TRIM(m.content)) > 0
                            )
                       )
                     ORDER BY p.update_time DESC, p.id DESC
                    """);
        } catch (Exception ex) {
            log.warn("list groups with messages failed: {}", ex.getMessage());
            return new ArrayList<>();
        }
    }

    /** 群名匹配，且 inbox 或群消息里已经有订单正文。 */
    public List<Map<String, Object>> listMatchedGroupsWithMessages(String keyword) {
        String kw = normalizeKeyword(keyword);
        try {
            return jdbc.queryForList("""
                    SELECT p.open_conversation_id, p.title
                      FROM robot_group_profile p
                     WHERE p.is_active = 1 AND p.enabled = 1
                       AND p.title LIKE CONCAT('%', ?, '%')
                       AND (
                            EXISTS (
                                SELECT 1 FROM robot_order_inbox i
                                 WHERE i.open_conversation_id = p.open_conversation_id
                                   AND i.is_active = 1
                                   AND i.content IS NOT NULL
                                   AND CHAR_LENGTH(TRIM(i.content)) > 0
                            )
                            OR EXISTS (
                                SELECT 1 FROM robot_order_group_msg m
                                 WHERE m.open_conversation_id = p.open_conversation_id
                                   AND m.is_active = 1
                                   AND m.content IS NOT NULL
                                   AND CHAR_LENGTH(TRIM(m.content)) > 0
                            )
                       )
                     ORDER BY p.update_time DESC, p.id DESC
                    """, kw);
        } catch (Exception ex) {
            log.warn("list order groups with messages failed: {}", ex.getMessage());
            return new ArrayList<>();
        }
    }

    public void markRuleRun(Long ruleId, String message) {
        String msg = message == null ? "" : message;
        if (msg.length() > 500) {
            msg = msg.substring(0, 500);
        }
        jdbc.update("""
                UPDATE robot_order_import_rule
                   SET last_run_at = NOW(), last_run_msg = ?, last_run_day = ?
                 WHERE id = ? AND is_active = 1
                """, msg, LocalDate.now().toString(), ruleId);
        jdbc.update("""
                UPDATE robot_order_import_config
                   SET last_run_at = NOW(), last_run_msg = ?
                 WHERE id = 1
                """, msg);
    }

    private void requireRule(Long id) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(1) FROM robot_order_import_rule WHERE id = ? AND is_active = 1
                """, Integer.class, id);
        if (n == null || n == 0) {
            throw new BusinessException("规则不存在");
        }
    }

    private void ensureGlobal() {
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(1) FROM robot_order_import_config WHERE id = 1", Integer.class);
        if (cnt == null || cnt == 0) {
            jdbc.update("""
                    INSERT INTO robot_order_import_config
                      (id, enabled, group_title_keyword, daily_collect_time, unify_change_enabled, result_hint, update_by, is_active)
                    VALUES (1, 1, ?, ?, 1, ?, 'system', 1)
                    """,
                    OrderImportConfigDefaults.GROUP_KEYWORD,
                    OrderImportConfigDefaults.DAILY_COLLECT_TIME,
                    OrderImportConfigDefaults.RESULT_HINT);
        }
    }

    private void ensureDefaultRule() {
        ensureGlobal();
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(1) FROM robot_order_import_rule WHERE is_active = 1", Integer.class);
        if (cnt != null && cnt > 0) {
            return;
        }
        // 从旧单行配置迁移关键字/时刻；否则写入默认「下单@16:00」
        Map<String, Object> legacy = null;
        try {
            legacy = jdbc.queryForMap("""
                    SELECT group_title_keyword, daily_collect_time, enabled, unify_change_enabled
                      FROM robot_order_import_config WHERE id = 1
                    """);
        } catch (Exception ignored) {
            // ignore
        }
        String keyword = OrderImportConfigDefaults.GROUP_KEYWORD;
        String time = OrderImportConfigDefaults.DAILY_COLLECT_TIME;
        int enabled = 1;
        int unify = 1;
        if (legacy != null) {
            keyword = str(legacy.get("group_title_keyword"), keyword);
            time = normalizeTime(str(legacy.get("daily_collect_time"), time));
            enabled = toInt(legacy.get("enabled"), 1);
            unify = toInt(legacy.get("unify_change_enabled"), 1);
        }
        jdbc.update("""
                INSERT INTO robot_order_import_rule
                  (rule_name, group_title_keyword, collect_time, enabled, unify_change_enabled,
                   result_hint, sort_order, create_by, update_by, is_active)
                VALUES (?, ?, ?, ?, ?, ?, 10, 'system', 'system', 1)
                """, OrderImportConfigDefaults.DEFAULT_RULE_NAME, keyword, time, enabled, unify,
                OrderImportConfigDefaults.RESULT_HINT);
    }

    private int nextSort() {
        Integer max = jdbc.queryForObject(
                "SELECT COALESCE(MAX(sort_order), 0) FROM robot_order_import_rule WHERE is_active = 1",
                Integer.class);
        return (max == null ? 0 : max) + 10;
    }

    private Long firstEnabledRuleId() {
        return jdbc.query("""
                SELECT id FROM robot_order_import_rule
                 WHERE is_active = 1 AND enabled = 1
                 ORDER BY sort_order ASC, id ASC
                 LIMIT 1
                """, rs -> rs.next() ? rs.getLong(1) : null);
    }

    private static String hintOf(RobotOrderImportRuleDTO dto) {
        String hint = dto == null || dto.getResultHint() == null ? "" : dto.getResultHint().trim();
        if (!StringUtils.hasText(hint)) {
            hint = OrderImportConfigDefaults.RESULT_HINT;
        }
        if (hint.length() > 1000) {
            hint = hint.substring(0, 1000);
        }
        return hint;
    }

    private static String normalizeKeyword(String raw) {
        String keyword = StringUtils.hasText(raw) ? raw.trim() : OrderImportConfigDefaults.GROUP_KEYWORD;
        if (keyword.length() > 64) {
            keyword = keyword.substring(0, 64);
        }
        return keyword;
    }

    private static String normalizeTime(String raw) {
        String t = StringUtils.hasText(raw) ? raw.trim() : OrderImportConfigDefaults.DAILY_COLLECT_TIME;
        if (!t.matches("^([01]\\d|2[0-3]):[0-5]\\d$")) {
            throw new BusinessException("时刻格式应为 HH:mm，如 16:00");
        }
        return t;
    }

    private static int onOff(Integer v) {
        return v != null && v == 1 ? 1 : 0;
    }

    private static String currentUser() {
        try {
            String u = SecurityUtils.getCurrentUsername();
            return StringUtils.hasText(u) ? u : "system";
        } catch (Exception ex) {
            return "system";
        }
    }

    private static String str(Object v, String def) {
        if (v == null) {
            return def;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? def : s;
    }

    private static int toInt(Object v, int def) {
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v == null) {
            return def;
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (Exception ex) {
            return def;
        }
    }
}
