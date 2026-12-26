package uk.appsthatmatter.koonj.server.service;

import uk.appsthatmatter.koonj.server.entity.TransferWindow;
import uk.appsthatmatter.koonj.server.entity.TransferWindow.Mode;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.Predicate;

/** Weekly transfer windows read in a time zone, so that office hours keep their local time when the clocks change. */
record TransferSchedule(ZoneId zone, List<TransferWindow> windows) {
    /** Windows repeat weekly, and the last one may run into the next day. */
    private static final int HORIZON_DAYS = 9;

    /** What applies at a moment. {@code null} means no limit. */
    record Limits(boolean blocked, Integer maxFiles, Long bytesPerSecond) {}

    static TransferSchedule parse(String zone, List<TransferWindow> windows) {
        try {
            return new TransferSchedule(ZoneId.of(zone.strip()), windows);
        } catch (DateTimeException unknown) {
            throw new IllegalArgumentException("Choose a valid time zone");
        }
    }

    /** Refuses windows without effect and schedules that never let a transfer run. Drops what does not apply to a mode. */
    TransferSchedule checked() {
        var clean = windows.stream().map(window -> {
            boolean block = window.mode() == Mode.BLOCK;
            if (!block && window.maxFiles() == null && window.maxBytesPerSecond() == null) {
                throw new IllegalArgumentException("Set a file or bandwidth limit for each window that limits transfers");
            }
            return new TransferWindow(window.days(), minutes(window.start()), minutes(window.end()), window.mode(),
                    block ? null : window.maxFiles(), block ? null : window.maxBytesPerSecond());
        }).toList();
        // Without clock changes, so that the answer does not depend on the date.
        var week = new TransferSchedule(ZoneOffset.UTC, clean);
        Instant now = Instant.EPOCH;
        if (week.at(now).blocked() && week.blockedUntil(now) == null) {
            throw new IllegalArgumentException("Leave some time in the week when transfers can run");
        }
        return new TransferSchedule(zone, clean);
    }

    private static LocalTime minutes(LocalTime time) { return time.withSecond(0).withNano(0); }

    boolean limitsFiles() { return windows.stream().anyMatch(window -> window.maxFiles() != null); }

    /** The strictest limits of the windows that are open. */
    Limits at(Instant when) {
        var local = LocalDateTime.ofInstant(when, zone);
        boolean blocked = false;
        Integer files = null;
        Long bytes = null;
        for (var window : windows) {
            if (!open(window, local)) continue;
            blocked |= window.mode() == Mode.BLOCK;
            if (window.maxFiles() != null && (files == null || window.maxFiles() < files)) files = window.maxFiles();
            if (window.maxBytesPerSecond() != null && (bytes == null || window.maxBytesPerSecond() < bytes)) bytes = window.maxBytesPerSecond();
        }
        return new Limits(blocked, files, bytes);
    }

    private static boolean open(TransferWindow window, LocalDateTime local) {
        var time = local.toLocalTime();
        boolean today = window.days().contains(local.getDayOfWeek()) && !time.isBefore(window.start());
        if (window.end().isAfter(window.start())) return today && time.isBefore(window.end());
        return today || (window.days().contains(local.getDayOfWeek().minus(1)) && time.isBefore(window.end()));
    }

    /** When transfers may run again, across windows that follow each other, or {@code null} if never. */
    Instant blockedUntil(Instant when) { return next(when, limits -> !limits.blocked()); }

    /** When the current limits change, or {@code null} if they never do. */
    Instant changesAfter(Instant when) {
        var current = at(when);
        return next(when, limits -> !Objects.equals(limits, current));
    }

    private Instant next(Instant when, Predicate<Limits> wanted) {
        var rules = zone.getRules();
        var changes = new TreeSet<Instant>();
        LocalDate first = LocalDate.ofInstant(when, zone);
        for (int day = 0; day < HORIZON_DAYS; day++) {
            for (var window : windows) {
                for (var time : List.of(window.start(), window.end())) {
                    var local = first.plusDays(day).atTime(time);
                    // An hour that repeats has two offsets. One that is skipped has none, and starts with the clock change.
                    rules.getValidOffsets(local).forEach(offset -> changes.add(local.toInstant(offset)));
                }
            }
        }
        Instant end = first.plusDays(HORIZON_DAYS).atStartOfDay(zone).toInstant();
        for (var change = rules.nextTransition(when); change != null && change.getInstant().isBefore(end);
                change = rules.nextTransition(change.getInstant())) changes.add(change.getInstant());
        return changes.tailSet(when, false).stream().filter(change -> wanted.test(at(change))).findFirst().orElse(null);
    }
}
