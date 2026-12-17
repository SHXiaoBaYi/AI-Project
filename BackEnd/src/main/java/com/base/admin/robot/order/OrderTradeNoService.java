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
        LocalDate date = tradeDate == null ? LocalDate.now() : tradeDate;
        String period = StringUtils.hasText(periodCode) ? periodCode.trim() : currentPeriod(LocalTime.now());
        assignLines(boutique, BOUTIQUE_PREFIX, date, period, 1);
        assignLines(cold, COLD_PREFIX, date, period, 1);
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
