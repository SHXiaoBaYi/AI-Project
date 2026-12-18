package com.base.admin.robot.order;

import com.base.admin.domain.vo.RobotOrderTradePeriodVO;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 只有正文写了「加单」才算加单。没写的仍是当前时段的普通订单。
 * 加单可以写到时段结束后的 1 小时，并算进刚结束的那一段。
 * 默认下午段 20:00 结束、21:00 只出这一段加单；上午段 14:00 结束、15:00 只出这一段加单。
 * 两段加单时间窗不重叠：上一段若正好在本段起点结束，本段开头的 1 小时仍算上一段的加单。
 */
public final class OrderAddonIntent {

    public static final int GRACE_HOURS = 1;
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private OrderAddonIntent() {
    }

    /** @小灵通 加单完毕 / 加单完成 / 加单结束。带了收货人和地址的仍是订单。 */
    public static boolean isDoneCommand(String text) {
        String compact = compact(text);
        if (!StringUtils.hasText(compact) || compact.length() > 24) {
            return false;
        }
        if (!compact.contains("加单完毕") && !compact.contains("加单完成") && !compact.contains("加单结束")) {
            return false;
        }
        boolean order = (compact.contains("收货人") || compact.contains("收件人")) && compact.contains("地址");
        return !order;
    }

    /** 正文里明确写了加单，且不是收口指令。没写加单、或写的是不加单，都不是加单。 */
    /**
     * 原文列是否加单。contentExpr 是 SQL 表达式，例如 IFNULL(r.content, '')。
     * 和 {@link #isAddonOrder} 同一口径：写了加单，且不是不加单、也不是加单完毕。
     */
    public static String sqlIsAddon(String contentExpr) {
        return "(" + contentExpr + " LIKE '%加单%'"
                + " AND " + contentExpr + " NOT LIKE '%不加单%'"
                + " AND " + contentExpr + " NOT LIKE '%不要加单%'"
                + " AND " + contentExpr + " NOT LIKE '%非加单%'"
                + " AND " + contentExpr + " NOT LIKE '%加单完毕%'"
                + " AND " + contentExpr + " NOT LIKE '%加单完成%'"
                + " AND " + contentExpr + " NOT LIKE '%加单结束%')";
    }

    public static boolean isAddonOrder(String text) {
        if (!StringUtils.hasText(text) || isDoneCommand(text)) {
            return false;
        }
        String compact = compact(text);
        if (compact.contains("不加单") || compact.contains("不要加单") || compact.contains("非加单")) {
            return false;
        }
        return compact.contains("加单");
    }

    public static boolean contains(OrderShipPeriod.Range window, LocalDateTime at) {
        return window != null && at != null
                && !at.isBefore(window.start()) && at.isBefore(window.endExclusive());
    }

    /**
     * 加单完毕看哪一段：时段结束后的 1 小时内，收的是刚结束的那一段；过了这 1 小时看当前段。
     */
    public static OrderShipPeriod.Range targetPeriod(LocalDateTime now, List<RobotOrderTradePeriodVO> periods) {
        LocalDateTime at = now == null ? LocalDateTime.now() : now;
        OrderShipPeriod.Range previous = OrderShipPeriod.previous(at, periods);
        if (previous != null && at.isBefore(previous.endExclusive().plusHours(GRACE_HOURS))) {
            return previous;
        }
        OrderShipPeriod.Range current = OrderShipPeriod.current(at, periods);
        return current != null ? current : previous;
    }

    /** 这一段要汇总的加单时间窗。 */
    public static OrderShipPeriod.Range window(OrderShipPeriod.Range period, boolean previousEndsAtStart) {
        LocalDateTime from = previousEndsAtStart ? period.start().plusHours(GRACE_HOURS) : period.start();
        LocalDateTime to = period.endExclusive().plusHours(GRACE_HOURS);
        return new OrderShipPeriod.Range(from, to, period.code(), period.label());
    }

    /** 是否有时段正好在 start 结束。空配置按默认 A 14:00、B 20:00。 */
    public static boolean previousPeriodEndsAt(List<RobotOrderTradePeriodVO> periods, LocalTime start) {
        if (start == null) {
            return false;
        }
        boolean any = false;
        if (periods != null) {
            for (RobotOrderTradePeriodVO period : periods) {
                if (period == null || (period.getEnabled() != null && period.getEnabled() != 1)) {
                    continue;
                }
                LocalTime end = parse(period.getEndTime());
                if (end == null) {
                    continue;
                }
                any = true;
                if (start.equals(end) || (isEndOfDay(end) && LocalTime.MIDNIGHT.equals(start))) {
                    return true;
                }
            }
        }
        if (any) {
            return false;
        }
        return LocalTime.of(14, 0).equals(start) || LocalTime.of(20, 0).equals(start);
    }

    private static boolean isEndOfDay(LocalTime end) {
        return end.getHour() == 23 && end.getMinute() == 59;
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

    private static String compact(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "");
    }
}
