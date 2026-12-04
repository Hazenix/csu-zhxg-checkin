package cn.csu.zhixue.checkin;

import org.junit.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.junit.Assert.assertEquals;

public final class CheckinScheduleTest {
    private final ZoneId china = ZoneId.of("Asia/Shanghai");

    @Test public void schedulesTodayBeforeNine() {
        long expected = LocalDateTime.of(2026, 12, 4, 21, 0).atZone(china).toInstant().toEpochMilli();
        assertEquals(expected, CheckinSchedule.nextDailyEpochMillis(
                LocalDateTime.of(2026, 12, 4, 20, 59), china));
    }

    @Test public void schedulesTomorrowAtNine() {
        long expected = LocalDateTime.of(2026, 12, 5, 21, 0).atZone(china).toInstant().toEpochMilli();
        assertEquals(expected, CheckinSchedule.nextDailyEpochMillis(
                LocalDateTime.of(2026, 12, 4, 21, 0), china));
    }
}
