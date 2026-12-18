package com.base.admin.robot.order;

import com.base.admin.domain.vo.RobotOrderTradePeriodVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 交易单号：精品 kfb、冷鲜 kfSF + 当前日期 + 当天时间段代号 + 该时间段内序号。
 * 例：kfb2026-12-11B-001
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderTradeNoService {

    public static final String BOUTIQUE_PREFIX = "kfb";
    public static final String COLD_PREFIX = "kfSF";

    private final JdbcTemplate jdbc;
    private final OrderImportConfigService configService;

    public void assign(List<OrderLine> boutique, List<OrderLine> cold) {
        assign(boutique, cold, "");
    }

    /** periodCode 有值时按该时段编号，否则按当前时刻落在的时段。每个时段的文件都从 001 起。 */
    public void assign(List<OrderLine> boutique, List<OrderLine> cold, String periodCode) {
        assign(boutique, cold, periodCode, null);
    }

    public void assign(List<OrderLine> boutique, List<OrderLine> cold, String periodCode, LocalDate tradeDate) {
        assign(boutique, cold, periodCode, tradeDate, 1, 1);
    }

    /**
     * boutiqueStartSeq、coldStartSeq 从 1 起。普通报单仍从 1 开始。
     * 加单完毕多次导出时传入这一段已经用过的下一个序号，精品和冷鲜各自累加。
     */
    public void assign(List<OrderLine> boutique, List<OrderLine> cold, String periodCode, LocalDate tradeDate,
                       int boutiqueStartSeq, int coldStartSeq) {
        LocalDate date = tradeDate == null ? LocalDate.now() : tradeDate;
        String period = StringUtils.hasText(periodCode) ? periodCode.trim() : currentPeriod(LocalTime.now());
        assignLines(boutique, BOUTIQUE_PREFIX, date, period, Math.max(1, boutiqueStartSeq));
        assignLines(cold, COLD_PREFIX, date, period, Math.max(1, coldStartSeq));
    }

    /** 这一段加单下一次该用的序号。没有记录时从 1 开始。 */
    public int peekSeq(LocalDate tradeDate, String periodCode) {
        if (jdbc == null || tradeDate == null || !StringUtils.hasText(periodCode)) {
            return 1;
        }
        try {
            Integer seq = jdbc.queryForObject("""
                    SELECT next_seq FROM robot_order_trade_seq
                     WHERE biz_date = ? AND period_code = ?
                    """, Integer.class, tradeDate.toString(), periodCode.trim());
            return seq == null || seq < 1 ? 1 : seq;
        } catch (Exception ex) {
            log.warn("读取加单序号失败 date={} period={}: {}", tradeDate, periodCode, ex.getMessage());
            return 1;
        }
    }

    /** 记下这一段加单已经用到的下一个序号。更小的值不会把序号退回去。 */
    public void storeSeq(LocalDate tradeDate, String periodCode, int nextSeq) {
        if (jdbc == null || tradeDate == null || !StringUtils.hasText(periodCode) || nextSeq < 1) {
            return;
        }
        jdbc.update("""
                INSERT INTO robot_order_trade_seq (biz_date, period_code, next_seq)
                VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE next_seq = GREATEST(next_seq, VALUES(next_seq))
                """, tradeDate.toString(), periodCode.trim(), nextSeq);
    }

    /** 这批行里已经写出的最大序号的下一个。没有单号时保持 startSeq。 */
    public static int nextAfter(List<OrderLine> lines, int startSeq) {
        int start = Math.max(1, startSeq);
        int max = start - 1;
        if (lines != null) {
            for (OrderLine line : lines) {
                if (line == null || line.getTradeNo() == null) {
                    continue;
                }
                int dash = line.getTradeNo().lastIndexOf('-');
                if (dash < 0 || dash >= line.getTradeNo().length() - 1) {
                    continue;
                }
                try {
                    max = Math.max(max, Integer.parseInt(line.getTradeNo().substring(dash + 1).trim()));
                } catch (NumberFormatException ignored) {
                    // 不是序号尾缀的单号不参与累加
                }
            }
        }
        return max + 1;
    }

    public static void assignLocal(List<OrderLine> boutique, List<OrderLine> cold) {
        LocalDate today = LocalDate.now();
        String period = defaultPeriod(LocalTime.now());
        assignLines(boutique, BOUTIQUE_PREFIX, today, period, 1);
        assignLines(cold, COLD_PREFIX, today, period, 1);
    }

    public String currentPeriod(LocalTime now) {
        List<RobotOrderTradePeriodVO> periods = configService == null ? List.of() : configService.listPeriods();
        String hit = matchPeriod(now, periods);
        return StringUtils.hasText(hit) ? hit : defaultPeriod(now);
    }

    static String matchPeriod(LocalTime now, List<RobotOrderTradePeriodVO> periods) {
        if (now == null || periods == null) {
            return "";
        }
        for (RobotOrderTradePeriodVO p : periods) {
            if (p == null || p.getEnabled() == null || p.getEnabled() != 1) {
                continue;
            }
            LocalTime start = parseTime(p.getStartTime());
            LocalTime end = parseTime(p.getEndTime());
            if (start == null || end == null || !StringUtils.hasText(p.getPeriodCode())) {
                continue;
            }
            if (covers(now, start, end)) {
                return p.getPeriodCode().trim();
            }
        }
        return "";
    }

    static String defaultPeriod(LocalTime now) {
        LocalTime t = now == null ? LocalTime.now() : now;
        if (!t.isBefore(LocalTime.of(14, 0)) && t.isBefore(LocalTime.of(20, 0))) {
            return "B";
        }
        return "A";
    }

    static String format(String prefix, LocalDate date, String period, int seq) {
        return prefix + date + period + "-" + String.format("%03d", seq);
    }

    private static int assignLines(List<OrderLine> lines, String prefix, LocalDate date, String period, int seq) {
        if (lines == null || lines.isEmpty()) {
            return seq;
        }
        Map<String, String> assigned = new LinkedHashMap<>();
        for (OrderLine line : lines) {
            if (line == null) {
                continue;
            }
            String key = groupKey(line);
            String tradeNo = assigned.get(key);
            if (tradeNo == null) {
                tradeNo = format(prefix, date, period, seq++);
                assigned.put(key, tradeNo);
            }
            line.setTradeNo(tradeNo);
        }
        return seq;
    }

    private static String groupKey(OrderLine line) {
        return nullToEmpty(line.getReceiverName()) + "|"
                + nullToEmpty(line.getReceiverMobile()) + "|"
                + nullToEmpty(StringUtils.hasText(line.getFullAddress()) ? line.getFullAddress() : line.getRawAddress())
                + "|" + nullToEmpty(line.getSenderMobile());
    }

    private static boolean covers(LocalTime now, LocalTime start, LocalTime end) {
        if (end.equals(LocalTime.of(23, 59))) {
            return !now.isBefore(start);
        }
        if (end.isAfter(start) || end.equals(start)) {
            return !now.isBefore(start) && now.isBefore(end);
        }
        return !now.isBefore(start) || now.isBefore(end);
    }

    private static LocalTime parseTime(String raw) {
        if (!StringUtils.hasText(raw) || !raw.trim().matches("^([01]\\d|2[0-3]):[0-5]\\d$")) {
            return null;
        }
        return LocalTime.parse(raw.trim());
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    static List<RobotOrderTradePeriodVO> defaults() {
        List<RobotOrderTradePeriodVO> list = new ArrayList<>();
        list.add(period("B", "14:00", "20:00"));
        list.add(period("A", "20:00", "14:00"));
        return list;
    }

    private static RobotOrderTradePeriodVO period(String code, String start, String end) {
        RobotOrderTradePeriodVO vo = new RobotOrderTradePeriodVO();
        vo.setPeriodCode(code);
        vo.setStartTime(start);
        vo.setEndTime(end);
        vo.setEnabled(1);
        return vo;
    }
}
