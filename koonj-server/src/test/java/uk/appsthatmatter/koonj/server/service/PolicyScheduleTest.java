package uk.appsthatmatter.koonj.server.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class PolicyScheduleTest {
    private static final Instant NOW = Instant.parse("2026-01-10T12:00:00Z");

    @Test
    void keepsTheLocalTimeWhenTheClocksChange() {
        var nightly = PolicySchedule.parse("0 0 2 * * *", "Europe/London");
        assertThat(nightly.next(Instant.parse("2026-03-28T12:00:00Z"))).isEqualTo("2026-03-29T01:00:00Z");
        assertThat(nightly.next(Instant.parse("2026-10-24T12:00:00Z"))).isEqualTo("2026-10-25T02:00:00Z");
    }

    @Test
    void runsOncePerNightWhenItsHourIsMissingOrRepeated() {
        var schedule = PolicySchedule.parse("0 30 1 * * *", "Europe/London");
        // 01:30 does not exist on 29 March and happens twice on 25 October.
        assertThat(schedule.upcoming(Instant.parse("2026-03-28T12:00:00Z"), 2)).hasSize(2).last().isEqualTo(Instant.parse("2026-03-30T00:30:00Z"));
        assertThat(schedule.upcoming(Instant.parse("2026-10-24T12:00:00Z"), 2)).hasSize(2).last().isEqualTo(Instant.parse("2026-10-26T01:30:00Z"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"nonsense", "0 0 2 * *", "0 0 25 * * *", "0 0 0 30 2 *", "* * * * * *", "0 */10 * * * *", "0 0,5 0 1 12 *"})
    void refusesInvalidEmptyAndFrequentSchedules(String cron) {
        assertThatIllegalArgumentException().isThrownBy(() -> PolicySchedule.parse(cron, "UTC").checked(NOW));
    }

    @Test
    void acceptsEveryFifteenMinutesAndRefusesUnknownZones() {
        assertThat(PolicySchedule.parse("0 */15 * * * *", "UTC").checked(NOW).next(NOW)).isEqualTo("2026-01-10T12:15:00Z");
        assertThatIllegalArgumentException().isThrownBy(() -> PolicySchedule.parse("0 0 2 * * *", "Mars/Base")).withMessageContaining("time zone");
    }
}
