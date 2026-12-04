package com.base.admin.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HrTaskDeadlineCycleTest {

    private static final LocalDate RECEIVED = LocalDate.of(2026, 11, 4);
    private static final LocalDate DEADLINE = LocalDate.of(2026, 12, 4);

    private static LocalDateTime at(int month, int day) {
        return LocalDate.of(2026, month, day).atTime(10, 0);
    }

    private static HrTaskDeadlineCycle.Decision score(LocalDate today, List<LocalDateTime> resumes) {
        return HrTaskDeadlineCycle.resolve(RECEIVED, DEADLINE, today, List.of(), resumes,
                month -> new int[] {0, 2});
    }

    @Test
    void twoResumesBeforeDeadlineMonthScoreInDeadlineMonth() {
        HrTaskDeadlineCycle.Decision decision = score(LocalDate.of(2026, 12, 6),
                List.of(at(11, 10), at(11, 20)));
        assertTrue(decision.done());
        assertEquals(DEADLINE, decision.deadline());
        assertEquals(YearMonth.of(2026, 12), YearMonth.from(decision.deadline()));
        assertEquals(at(11, 20), decision.doneAt());
        assertEquals("QUALIFIED_RESUME", decision.reason());
    }

    @Test
    void splitAcrossDeadlineMonthStillScoresInDeadlineMonth() {
        HrTaskDeadlineCycle.Decision decision = score(LocalDate.of(2026, 12, 6),
                List.of(at(11, 20), at(12, 2)));
        assertTrue(decision.done());
        assertEquals(DEADLINE, decision.deadline());
        assertEquals(at(12, 2), decision.doneAt());
    }

    @Test
    void resumeBeforeMissedDeadlineIsVoidWhenCycleRolls() {
        HrTaskDeadlineCycle.Decision decision = score(LocalDate.of(2026, 12, 6),
                List.of(at(11, 20), at(12, 6)));
        assertFalse(decision.done());
        assertEquals(LocalDate.of(2026, 12, 4), decision.windowStart());
        assertEquals(LocalDate.of(2027, 1, 4), decision.deadline());
    }

    @Test
    void resumesOnOrAfterRolledStartCanScoreInNextDeadlineMonth() {
        HrTaskDeadlineCycle.Decision decision = score(LocalDate.of(2026, 12, 6),
                List.of(at(11, 20), at(12, 5), at(12, 6)));
        assertTrue(decision.done());
        assertEquals(LocalDate.of(2026, 12, 4), decision.windowStart());
        assertEquals(LocalDate.of(2027, 1, 4), decision.deadline());
        assertEquals(at(12, 6), decision.doneAt());
    }

    @Test
    void missedDeadlineWithoutEnoughResumesStaysOpenOnRolledDeadline() {
        HrTaskDeadlineCycle.Decision decision = score(LocalDate.of(2026, 12, 6), List.of(at(11, 20)));
        assertFalse(decision.done());
        assertEquals(LocalDate.of(2026, 12, 4), decision.windowStart());
        assertEquals(LocalDate.of(2027, 1, 4), decision.deadline());
    }

    @Test
    void resumeOnDeadlineDayCountsForThatCycle() {
        HrTaskDeadlineCycle.Decision decision = score(LocalDate.of(2026, 12, 6),
                List.of(at(11, 20), at(12, 4)));
        assertTrue(decision.done());
        assertEquals(DEADLINE, decision.deadline());
    }
}
