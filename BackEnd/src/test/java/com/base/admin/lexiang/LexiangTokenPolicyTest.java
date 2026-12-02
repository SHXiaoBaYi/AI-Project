package com.base.admin.lexiang;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LexiangTokenPolicyTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 2, 10, 0, 0);

    @Test
    void usesTokenWhileOutsideRefreshWindow() {
        LexiangTokenPolicy.Decision decision = LexiangTokenPolicy.decide(
                NOW, NOW.plusHours(2), 300, NOW.minusMinutes(1), 1, 20, 600);
        assertEquals(LexiangTokenPolicy.Decision.USE, decision);
    }

    @Test
    void refreshesInsideAheadWindowWhenQuotaRemains() {
        LexiangTokenPolicy.Decision decision = LexiangTokenPolicy.decide(
                NOW, NOW.plusMinutes(2), 300, NOW.minusMinutes(1), 1, 20, 600);
        assertEquals(LexiangTokenPolicy.Decision.REFRESH, decision);
    }

    @Test
    void keepsUsableTokenWhenRefreshIsRateLimited() {
        LexiangTokenPolicy.Decision decision = LexiangTokenPolicy.decide(
                NOW, NOW.plusMinutes(2), 300, NOW.minusMinutes(1), 20, 20, 600);
        assertEquals(LexiangTokenPolicy.Decision.USE, decision);
    }

    @Test
    void rejectsExpiredTokenWhenWindowIsFull() {
        LexiangTokenPolicy.Decision decision = LexiangTokenPolicy.decide(
                NOW, NOW.minusSeconds(1), 300, NOW.minusMinutes(1), 20, 20, 600);
        assertEquals(LexiangTokenPolicy.Decision.REJECT, decision);
    }

    @Test
    void refreshesAfterRateWindowRollsOver() {
        LexiangTokenPolicy.Decision decision = LexiangTokenPolicy.decide(
                NOW, NOW.minusSeconds(1), 300, NOW.minusMinutes(11), 20, 20, 600);
        assertEquals(LexiangTokenPolicy.Decision.REFRESH, decision);
        assertEquals(0, LexiangTokenPolicy.effectiveFetchCount(NOW, NOW.minusMinutes(11), 20, 600));
        LexiangTokenPolicy.Window window = LexiangTokenPolicy.nextWindow(NOW, NOW.minusMinutes(11), 20, 600);
        assertEquals(NOW, window.startedAt());
        assertEquals(1, window.fetchCount());
    }

    @Test
    void refreshesWhenNoTokenExists() {
        LexiangTokenPolicy.Decision decision = LexiangTokenPolicy.decide(
                NOW, null, 300, null, 0, 20, 600);
        assertEquals(LexiangTokenPolicy.Decision.REFRESH, decision);
    }
}
