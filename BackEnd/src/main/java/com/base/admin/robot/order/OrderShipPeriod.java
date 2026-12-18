package com.base.admin.robot.order;

import com.base.admin.domain.vo.RobotOrderTradePeriodVO;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 配置时间段。手动出表先取 {@link #current}，没有订单再取 {@link #previous}。
 * 时段调度仍只用上一段。时段结束时刻不含在本段内，23:59 含在该段内。
 * <p>
 * 业务日（一天汇总）：D 14:00（含）～ D+1 14:00（不含）= B 下午（14:00–20:00）+ A 上午（20:00–次日14:00）。
 */
public final class OrderShipPeriod {

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter LABEL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    /** 业务日切换点：与默认 A 开始 / B 结束一致。 */
    public static final LocalTime BUSINESS_DAY_EDGE = LocalTime.of(14, 0);

    private OrderShipPeriod() {
    }

    public record Range(LocalDateTime start, LocalDateTime endExclusive, String code, String label) {
    }

    /**
     * 当前时刻所属业务日 D：&lt;14:00 仍属昨日业务日；≥14:00 属今日业务日。
     */
    public static LocalDate businessDayOf(LocalDateTime now) {
        LocalDateTime at = now == null ? LocalDateTime.now() : now;
        if (at.toLocalTime().isBefore(BUSINESS_DAY_EDGE)) {
            return at.toLocalDate().minusDays(1);
        }
        return at.toLocalDate();
    }

    /**
     * 交易单号、报单和审单节点用时段结束那天。
     * 20:00 到次日 14:00 的段写 14:00 当天，不写前一天。
     */
    public static LocalDate tradeDate(Range range) {
        if (range == null || range.endExclusive() == null) {
            return LocalDate.now();
        }
        return range.endExclusive().minusSeconds(1).toLocalDate();
    }

    /**
     * 加单交易号和加单报单节点用这一段开始那天。
     * 14:00–20:00、20:00–次日 14:00 都写开始那天，不写次日。
     */
    public static LocalDate addonTradeDate(Range range) {
        if (range == null || range.start() == null) {
            return LocalDate.now();
        }
        return range.start().toLocalDate();
    }

    /**
     * 加单代号。14:00–20:00 是 AJD，20:00–次日 14:00 是 BJD。
     * 按业务日里的先后排：下午先出的一段是 A，跨夜后出的一段是 B。
     */
    public static String addonPeriodCode(Range range) {
        if (range == null || range.start() == null) {
            return "JD";
        }
        LocalTime start = range.start().toLocalTime();
        if (LocalTime.of(14, 0).equals(start)) {
            return "AJD";
        }
        if (LocalTime.of(20, 0).equals(start)) {
            return "BJD";
        }
        String code = range.code() == null ? "" : range.code().trim();
        return code + "JD";
    }

    /** 业务日 D 的窗口：[D 14:00, D+1 14:00)。 */
    public static Range businessDayRange(LocalDate businessDay) {
        LocalDate d = businessDay == null ? businessDayOf(LocalDateTime.now()) : businessDay;
        LocalDateTime start = d.atTime(BUSINESS_DAY_EDGE);
        LocalDateTime endExclusive = d.plusDays(1).atTime(BUSINESS_DAY_EDGE);
        String label = "DAY " + LABEL.format(start) + " 至 " + BUSINESS_DAY_EDGE.format(HM);
        return new Range(start, endExclusive, "DAY", label);
    }

    /** 当前时刻所在时段。落在时段空隙时返回 null。 */
    public static Range current(LocalDateTime now, List<RobotOrderTradePeriodVO> periods) {
        LocalDateTime at = now == null ? LocalDateTime.now() : now;
        List<Slot> slots = slots(periods);
        int idx = currentIndex(at.toLocalTime(), slots);
        if (idx < 0) {
            return null;
        }
        Slot cur = slots.get(idx);
        LocalDate day = cur.crossesMidnight() && at.toLocalTime().isBefore(cur.end())
                ? at.toLocalDate().minusDays(1)
                : at.toLocalDate();
        LocalDateTime start = day.atTime(cur.start());
        LocalDateTime endExclusive = endExclusive(day, cur);
        String label = cur.code() + " " + LABEL.format(start) + " 至 " + cur.end().format(HM);
        return new Range(start, endExclusive, cur.code(), label);
    }

    public static Range previous(LocalDateTime now, List<RobotOrderTradePeriodVO> periods) {
        LocalDateTime at = now == null ? LocalDateTime.now() : now;
        List<Slot> slots = slots(periods);
        int current = currentIndex(at.toLocalTime(), slots);
        Slot previous;
        LocalDate day;
        if (current > 0) {
            Slot cur = slots.get(current);
            previous = slots.get(current - 1);
            day = cur.crossesMidnight() && at.toLocalTime().isBefore(cur.end())
                    ? at.toLocalDate().minusDays(1)
                    : at.toLocalDate();
        } else if (current == 0) {
            previous = slots.get(slots.size() - 1);
            day = at.toLocalDate().minusDays(1);
        } else {
            int ended = lastEndedIndex(at.toLocalTime(), slots);
            if (ended >= 0) {
                previous = slots.get(ended);
                day = at.toLocalDate();
            } else {
                previous = slots.get(slots.size() - 1);
                day = at.toLocalDate().minusDays(1);
            }
        }
        LocalDateTime start = day.atTime(previous.start());
        LocalDateTime endExclusive = endExclusive(day, previous);
        String label = previous.code() + " " + LABEL.format(start) + " 至 " + previous.end().format(HM);
        return new Range(start, endExclusive, previous.code(), label);
    }

    private static List<Slot> slots(List<RobotOrderTradePeriodVO> periods) {
        List<Slot> slots = new ArrayList<>();
        if (periods != null) {
            for (RobotOrderTradePeriodVO p : periods) {
                if (p == null || (p.getEnabled() != null && p.getEnabled() != 1)) {
                    continue;
                }
                LocalTime start = parse(p.getStartTime());
                LocalTime end = parse(p.getEndTime());
                if (start == null || end == null || !StringUtils.hasText(p.getPeriodCode())) {
                    continue;
                }
                slots.add(new Slot(p.getPeriodCode().trim(), start, end));
            }
        }
        if (slots.isEmpty()) {
            slots.add(new Slot("B", LocalTime.of(14, 0), LocalTime.of(20, 0)));
            slots.add(new Slot("A", LocalTime.of(20, 0), LocalTime.of(14, 0)));
        }
        slots.sort(Comparator.comparing(Slot::start));
        return slots;
    }

    private static int currentIndex(LocalTime now, List<Slot> slots) {
        for (int i = 0; i < slots.size(); i++) {
            if (covers(now, slots.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private static int lastEndedIndex(LocalTime now, List<Slot> slots) {
        int hit = -1;
        for (int i = 0; i < slots.size(); i++) {
            LocalTime end = slots.get(i).end();
            boolean ended = end.getHour() == 23 && end.getMinute() == 59
                    ? now.isAfter(end)
                    : !now.isBefore(end);
            if (ended && !now.isBefore(slots.get(i).start())) {
                hit = i;
            }
        }
        return hit;
    }

    private static boolean covers(LocalTime now, Slot slot) {
        if (slot.end().getHour() == 23 && slot.end().getMinute() == 59) {
            return !now.isBefore(slot.start()) && !now.isAfter(slot.end());
        }
        if (slot.crossesMidnight()) {
            return !now.isBefore(slot.start()) || now.isBefore(slot.end());
        }
        return !now.isBefore(slot.start()) && now.isBefore(slot.end());
    }

    private static LocalDateTime endExclusive(LocalDate day, Slot slot) {
        LocalTime end = slot.end();
        if (end.getHour() == 23 && end.getMinute() == 59) {
            return day.plusDays(1).atStartOfDay();
        }
        if (slot.crossesMidnight()) {
            return day.plusDays(1).atTime(end);
        }
        return day.atTime(end);
    }

    private static LocalTime parse(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String text = raw.trim();
        if (text.length() >= 5) {
            text = text.substring(0, 5);
        }
        try {
            return LocalTime.parse(text, HM);
        } catch (Exception ex) {
            return null;
        }
    }

    private record Slot(String code, LocalTime start, LocalTime end) {
        boolean crossesMidnight() {
            return end.isBefore(start);
        }
    }
}
