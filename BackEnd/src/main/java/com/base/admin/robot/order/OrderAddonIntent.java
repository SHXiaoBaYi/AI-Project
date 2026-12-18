package com.base.admin.robot.order;

import com.base.admin.domain.vo.RobotOrderTradePeriodVO;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 只有正文写了「加单」才算加单。没写的仍是当前时段的普通订单。
 * 当前时段里写下的加单，算进刚结束的上一段，不算进当前段自己的报单。
 * 上一段的加单时间窗从它开始，一直盖到下一段结束。例如 14:00 之后到 20:00 的加单，归 20:00–14:00 那一段。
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

    /**
     * 去掉单独的「加单」标记后，用来认出同一条订单。
     * 收录时整理过的正文不再带「加单」，普通汇总仍要靠这段正文把它排除。
     */
    public static String orderBodyKey(String text) {
        if (!StringUtils.hasText(text)) {
            return "";
        }
        StringBuilder body = new StringBuilder();
        for (String line : text.split("\\R")) {
            String compact = line.replaceAll("\\s+", "");
            if (!StringUtils.hasText(compact) || isAddonMarkLine(compact)) {
                continue;
            }
            body.append(compact);
        }
        String key = body.toString();
        return key.length() >= 12 ? key : "";
    }

    private static boolean isAddonMarkLine(String compact) {
        return "加单".equals(compact)
                || "此单加单".equals(compact)
                || "申请加单".equals(compact)
                || "此单申请加单".equals(compact)
                || (compact.startsWith("加单") && compact.length() <= 6);
    }

    public static boolean contains(OrderShipPeriod.Range window, LocalDateTime at) {
        return window != null && at != null
                && !at.isBefore(window.start()) && at.isBefore(window.endExclusive());
    }

    /**
     * 加单完毕核对的是上一段，交易编号用紧接着的这一段的起点。
     * 14:00 开始的这一段是 AJD，20:00 开始的这一段是 BJD，日期写起点那天。
     * 所以今天下午写下、归昨晚 20:00 到今天 14:00 的加单，编号是 kfb 当天 AJD。
     */
    public static OrderShipPeriod.Range tradeRange(OrderShipPeriod.Range supplemented,
                                                   List<RobotOrderTradePeriodVO> periods) {
        if (supplemented == null || supplemented.endExclusive() == null) {
            return supplemented;
        }
        OrderShipPeriod.Range writing = OrderShipPeriod.current(supplemented.endExclusive(), periods);
        return writing != null ? writing : supplemented;
    }

    /** 加单完毕核对刚结束的上一段。当前时段里的加单都往这一段上加。 */
    public static OrderShipPeriod.Range targetPeriod(LocalDateTime now, List<RobotOrderTradePeriodVO> periods) {
        LocalDateTime at = now == null ? LocalDateTime.now() : now;
        return OrderShipPeriod.previous(at, periods);
    }

    /**
     * 本条是否落在上次加单完毕之后、这次加单完毕之前（含这次时刻）。
     * 没有收录时间的，只在这一段还没有加单完毕过时带上，避免下一次把同一条再出一遍。
     */
    public static boolean inAddonSlice(LocalDateTime collectedAt, LocalDateTime afterExclusive,
                                       LocalDateTime untilInclusive, boolean includeUndated) {
        if (collectedAt == null) {
            return includeUndated;
        }
        if (afterExclusive != null && !collectedAt.isAfter(afterExclusive)) {
            return false;
        }
        return untilInclusive == null || !collectedAt.isAfter(untilInclusive);
    }

    /**
     * 这一段的加单时间窗：从本段开始，到下一段结束。
     * 下一段里新写的加单也算进来，因为当前时段的加单是往上一段加的。
     */
    public static OrderShipPeriod.Range window(OrderShipPeriod.Range period, List<RobotOrderTradePeriodVO> periods) {
        if (period == null || period.endExclusive() == null) {
            return period;
        }
        LocalDateTime from = period.start();
        OrderShipPeriod.Range following = OrderShipPeriod.current(period.endExclusive(), periods);
        LocalDateTime to = following == null || following.endExclusive() == null
                ? period.endExclusive().plusHours(GRACE_HOURS)
                : following.endExclusive();
        if (!to.isAfter(from)) {
            to = period.endExclusive().plusHours(GRACE_HOURS);
        }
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
