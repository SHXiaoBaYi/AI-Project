package com.base.admin.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 任务截止日期周期。
 * 完成日不晚于截止日期的，得分落在截止日期所在月；
 * 超过截止日期仍未达标的，按原周期顺延截止日期，从该截止日期重新计数；上一周期里更早的合格简历作废。
 */
public final class HrTaskDeadlineCycle {

    private static final int MAX_ROLLS = 48;

    private HrTaskDeadlineCycle() {
    }

    /** 某次顺延后的入职门槛、合格简历门槛。0 表示该方式不计。 */
    @FunctionalInterface
    public interface MonthTargets {
        int[] targets(YearMonth month);
    }

    public record Decision(LocalDate windowStart, LocalDate deadline, boolean done,
                           LocalDateTime doneAt, String reason) {
    }

    public static LocalDate cycleStart(LocalDate received, LocalDate deadline) {
        if (deadline == null) {
            return null;
        }
        if (received != null && received.isBefore(deadline)) {
            return received;
        }
        return deadline.minusMonths(1);
    }

    public static Period period(LocalDate start, LocalDate deadline) {
        if (start == null || deadline == null || !start.isBefore(deadline)) {
            return Period.ofMonths(1);
        }
        Period period = Period.between(start, deadline);
        if (period.isZero()) {
            return Period.ofMonths(1);
        }
        return period;
    }

    public static LocalDate roll(LocalDate deadline, Period cycle) {
        Period step = cycle == null || cycle.isZero() ? Period.ofMonths(1) : cycle;
        LocalDate next = deadline.plus(step);
        if (!next.isAfter(deadline)) {
            next = deadline.plusMonths(1);
        }
        return next;
    }

    /** 窗口 [start, end] 内第 target 个命中（含两端）。不足返回 null。 */
    public static LocalDateTime nthInWindow(List<LocalDateTime> hits, LocalDate start, LocalDate end, int target) {
        if (hits == null || start == null || end == null || target <= 0 || end.isBefore(start)) {
            return null;
        }
        List<LocalDateTime> sorted = new ArrayList<>();
        for (LocalDateTime hit : hits) {
            if (hit != null) {
                sorted.add(hit);
            }
        }
        sorted.sort(Comparator.naturalOrder());
        int seen = 0;
        for (LocalDateTime hit : sorted) {
            LocalDate day = hit.toLocalDate();
            if (day.isBefore(start) || day.isAfter(end)) {
                continue;
            }
            seen++;
            if (seen == target) {
                return hit;
            }
        }
        return null;
    }

    /**
     * 从原截止日期起按周期顺延，直到达标，或截止日期尚未过去。
     * 顺延后从上一个截止日期重新计数，更早的命中作废。
     * 入职门槛优先于合格简历；同一任务只产生一个截止日期。
     */
    public static Decision resolve(LocalDate received, LocalDate originalDeadline, LocalDate today,
                                   List<LocalDateTime> onboards, List<LocalDateTime> resumes,
                                   MonthTargets targets) {
        if (originalDeadline == null) {
            return null;
        }
        LocalDate asOf = today == null ? LocalDate.now() : today;
        LocalDate start = cycleStart(received, originalDeadline);
        Period cycle = period(start, originalDeadline);
        LocalDate end = originalDeadline;
        for (int i = 0; i < MAX_ROLLS; i++) {
            int[] need = targets == null ? new int[] {0, 0} : targets.targets(YearMonth.from(end));
            int onboardNeed = need == null || need.length < 1 ? 0 : need[0];
            int resumeNeed = need == null || need.length < 2 ? 0 : need[1];
            LocalDateTime onboardHit = nthInWindow(onboards, start, end, onboardNeed);
            if (onboardHit != null) {
                return new Decision(start, end, true, onboardHit, "ONBOARD");
            }
            LocalDateTime resumeHit = nthInWindow(resumes, start, end, resumeNeed);
            if (resumeHit != null) {
                return new Decision(start, end, true, resumeHit, "QUALIFIED_RESUME");
            }
            if (!end.isBefore(asOf)) {
                return new Decision(start, end, false, null, null);
            }
            LocalDate missed = end;
            end = roll(end, cycle);
            start = missed;
        }
        return new Decision(start, end, false, null, null);
    }
}
