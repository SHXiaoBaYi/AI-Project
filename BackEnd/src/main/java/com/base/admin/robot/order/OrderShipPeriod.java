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
 * 单聊生成发货单时，取当前时刻的上一个配置时间段。
 * 时段结束时刻不含在本段内，23:59 含在该段内。
 */
public final class OrderShipPeriod {

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter LABEL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private OrderShipPeriod() {
    }

    public record Range(LocalDateTime start, LocalDateTime endExclusive, String code, String label) {
    }

    public static Range previous(LocalDateTime now, List<RobotOrderTradePeriodVO> periods) {
        LocalDateTime at = now == null ? LocalDateTime.now() : now;
        List<Slot> slots = slots(periods);
        int current = currentIndex(at.toLocalTime(), slots);
        Slot previous;
        LocalDate day;
        if (current > 0) {
            previous = slots.get(current - 1);
            day = at.toLocalDate();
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
        LocalDateTime endExclusive = endExclusive(day, previous.end());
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
            slots.add(new Slot("A", LocalTime.of(0, 0), LocalTime.of(14, 0)));
            slots.add(new Slot("B", LocalTime.of(14, 0), LocalTime.of(23, 59)));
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
        if (now.isBefore(slot.start())) {
            return false;
        }
        if (slot.end().getHour() == 23 && slot.end().getMinute() == 59) {
            return !now.isAfter(slot.end());
        }
        return now.isBefore(slot.end());
    }

    private static LocalDateTime endExclusive(LocalDate day, LocalTime end) {
        if (end.getHour() == 23 && end.getMinute() == 59) {
            return day.plusDays(1).atStartOfDay();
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
    }
}
