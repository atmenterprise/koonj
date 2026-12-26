package uk.appsthatmatter.koonj.server.service;

import org.springframework.scheduling.support.CronExpression;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** A cron expression read in a time zone, so that a nightly run keeps its local time when the clocks change. */
record PolicySchedule(CronExpression cron, ZoneId zone) {
    static final Duration MIN_INTERVAL = Duration.ofMinutes(15);
    private static final int CHECKED_RUNS = 100;

    static PolicySchedule parse(String cron, String zone) {
        ZoneId parsedZone;
        try {
            parsedZone = ZoneId.of(zone.strip());
        } catch (DateTimeException unknown) {
            throw new IllegalArgumentException("Choose a valid time zone");
        }
        try {
            return new PolicySchedule(CronExpression.parse(cron.strip()), parsedZone);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Enter a valid cron expression with six fields: second, minute, hour, day, month and weekday");
        }
    }

    /** Refuses schedules that never run or that run too often. */
    PolicySchedule checked(Instant now) {
        var runs = upcoming(now, CHECKED_RUNS);
        if (runs.isEmpty()) throw new IllegalArgumentException("This schedule never runs");
        for (int index = 1; index < runs.size(); index++) {
            if (Duration.between(runs.get(index - 1), runs.get(index)).compareTo(MIN_INTERVAL) < 0) {
                throw new IllegalArgumentException("Leave at least " + MIN_INTERVAL.toMinutes() + " minutes between runs");
            }
        }
        return this;
    }

    /**
     * The first run after a time, or {@code null} when there is none. It counts in local time, so that a run in the hour that
     * repeats when the clocks go back happens once, and one in the hour that is left out in spring happens an hour later.
     */
    Instant next(Instant after) {
        LocalDateTime local = LocalDateTime.ofInstant(after, zone);
        while ((local = cron.next(local)) != null) {
            Instant next = local.atZone(zone).toInstant();
            if (next.isAfter(after)) return next;
        }
        return null;
    }

    List<Instant> upcoming(Instant after, int count) {
        var runs = new ArrayList<Instant>();
        for (Instant next = next(after); next != null && runs.size() < count; next = next(next)) runs.add(next);
        return runs;
    }
}
