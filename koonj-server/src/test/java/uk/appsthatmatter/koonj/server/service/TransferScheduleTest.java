package uk.appsthatmatter.koonj.server.service;

import org.junit.jupiter.api.Test;
import uk.appsthatmatter.koonj.server.entity.TransferWindow;
import uk.appsthatmatter.koonj.server.entity.TransferWindow.Mode;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static java.time.DayOfWeek.*;
import static org.assertj.core.api.Assertions.*;

class TransferScheduleTest {
    private static final Set<DayOfWeek> WORKDAYS = EnumSet.range(MONDAY, FRIDAY);
    private static final Set<DayOfWeek> EVERY_DAY = EnumSet.allOf(DayOfWeek.class);

    @Test
    void limitsOfficeHoursInLocalTime() {
        // Wednesday 1 July 2026, when London is an hour ahead of UTC.
        var schedule = schedule("Europe/London", limit(WORKDAYS, "09:00", "18:00", 4, 50_000_000L));
        assertThat(schedule.at(at("2026-07-01T07:59:59Z"))).isEqualTo(new TransferSchedule.Limits(false, null, null));
        assertThat(schedule.at(at("2026-07-01T08:00:00Z"))).isEqualTo(new TransferSchedule.Limits(false, 4, 50_000_000L));
        assertThat(schedule.at(at("2026-07-01T17:00:00Z")).maxFiles()).isNull();
        assertThat(schedule.changesAfter(at("2026-07-01T12:00:00Z"))).isEqualTo(at("2026-07-01T17:00:00Z"));
        // From Friday evening until Monday morning.
        assertThat(schedule.changesAfter(at("2026-07-03T20:00:00Z"))).isEqualTo(at("2026-07-06T08:00:00Z"));
    }

    @Test
    void overnightWindowBelongsToTheDayItStarts() {
        var schedule = schedule("UTC", block(Set.of(FRIDAY), "22:00", "06:00"));
        assertThat(schedule.at(at("2026-07-03T23:00:00Z")).blocked()).isTrue();
        assertThat(schedule.at(at("2026-07-04T05:59:00Z")).blocked()).isTrue();
        assertThat(schedule.at(at("2026-07-04T06:00:00Z")).blocked()).isFalse();
        assertThat(schedule.at(at("2026-07-03T05:00:00Z")).blocked()).isFalse();
        assertThat(schedule.blockedUntil(at("2026-07-03T23:00:00Z"))).isEqualTo(at("2026-07-04T06:00:00Z"));
    }

    @Test
    void appliesTheStrictestOfOverlappingWindowsAndJoinsBlocks() {
        var schedule = schedule("UTC", limit(EVERY_DAY, "09:00", "18:00", 8, 20_000_000L), limit(EVERY_DAY, "12:00", "13:00", 10, 5_000_000L),
                block(EVERY_DAY, "20:00", "22:00"), block(EVERY_DAY, "22:00", "00:00"));
        assertThat(schedule.at(at("2026-07-01T12:30:00Z"))).isEqualTo(new TransferSchedule.Limits(false, 8, 5_000_000L));
        assertThat(schedule.blockedUntil(at("2026-07-01T20:30:00Z"))).isEqualTo(at("2026-07-02T00:00:00Z"));
    }

    @Test
    void followsClockChanges() {
        // On 29 March 2026 London skips from 01:00 to 02:00. On 25 October 01:00 to 02:00 happens twice.
        var schedule = schedule("Europe/London", block(EVERY_DAY, "01:30", "03:00"));
        assertThat(schedule.at(at("2026-03-29T01:00:00Z")).blocked()).isTrue();
        assertThat(schedule.blockedUntil(at("2026-03-29T01:00:00Z"))).isEqualTo(at("2026-03-29T02:00:00Z"));
        assertThat(schedule.changesAfter(at("2026-03-29T00:00:00Z"))).isEqualTo(at("2026-03-29T01:00:00Z"));
        assertThat(schedule.at(at("2026-10-25T00:45:00Z")).blocked()).isTrue();
        assertThat(schedule.blockedUntil(at("2026-10-25T00:45:00Z"))).isEqualTo(at("2026-10-25T01:00:00Z"));
        assertThat(schedule.blockedUntil(at("2026-10-25T01:45:00Z"))).isEqualTo(at("2026-10-25T03:00:00Z"));
    }

    @Test
    void refusesUnusableSchedules() {
        assertThatThrownBy(() -> schedule("Mars/Base", block(EVERY_DAY, "01:00", "02:00"))).hasMessageContaining("time zone");
        assertThatThrownBy(() -> schedule("UTC", limit(EVERY_DAY, "01:00", "02:00", null, null)).checked()).hasMessageContaining("limit");
        assertThatThrownBy(() -> schedule("UTC", block(EVERY_DAY, "00:00", "00:00")).checked()).hasMessageContaining("Leave some time");
        assertThatThrownBy(() -> schedule("UTC", block(EVERY_DAY, "09:00", "18:00"), block(EVERY_DAY, "18:00", "09:00")).checked())
                .hasMessageContaining("Leave some time");
        assertThatCode(() -> schedule("UTC", block(EVERY_DAY, "09:00", "08:59")).checked()).doesNotThrowAnyException();
        // An open-ended limit is fine. It never changes.
        assertThat(schedule("UTC", limit(EVERY_DAY, "00:00", "00:00", 2, null)).checked().changesAfter(Instant.now())).isNull();
        var cleaned = schedule("UTC", new TransferWindow(EVERY_DAY, LocalTime.parse("01:00:30"), LocalTime.parse("02:00"), Mode.BLOCK, 3, 5_000_000L)).checked();
        assertThat(cleaned.windows()).containsExactly(block(EVERY_DAY, "01:00", "02:00"));
    }

    private static Instant at(String time) { return Instant.parse(time); }

    private static TransferSchedule schedule(String zone, TransferWindow... windows) { return TransferSchedule.parse(zone, List.of(windows)); }

    private static TransferWindow limit(Set<DayOfWeek> days, String start, String end, Integer files, Long bytes) {
        return new TransferWindow(days, LocalTime.parse(start), LocalTime.parse(end), Mode.LIMIT, files, bytes);
    }

    private static TransferWindow block(Set<DayOfWeek> days, String start, String end) {
        return new TransferWindow(days, LocalTime.parse(start), LocalTime.parse(end), Mode.BLOCK, null, null);
    }
}
