package uk.appsthatmatter.koonj.server.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import uk.appsthatmatter.koonj.server.entity.TransferJob;
import uk.appsthatmatter.koonj.server.repository.TransferLimitsRepository;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Applies the transfer windows of storage connections. The limits are totals: with RabbitMQ, workers share them through
 * PostgreSQL; otherwise one process runs every transfer and keeps count in memory. Recalls that someone is waiting for are
 * never limited.
 */
@Service
class TransferThrottle {
    private static final Logger LOG = LoggerFactory.getLogger(TransferThrottle.class);
    /** How long an edit or the start of a window can take to reach running transfers. */
    private static final long CACHE_NANOS = TimeUnit.SECONDS.toNanos(5);
    /** As the alert for stalled attempts: a worker that crashed must not use up the limit. */
    private static final Duration LIVE = Duration.ofSeconds(90);
    static final long MIN_CHARGE = 64 * 1024;
    private static final long MAX_CHARGE = 16 * 1024 * 1024;

    private final TransferLimitsRepository limits;
    private final TransferTransactionLocks locks;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;
    private final boolean distributed;
    private final Map<UUID, Cached> schedules = new ConcurrentHashMap<>();
    private final Map<UUID, Long> nextFree = new HashMap<>();
    private final Map<UUID, Integer> files = new HashMap<>();

    TransferThrottle(TransferLimitsRepository limits, TransferTransactionLocks locks, TransactionTemplate transaction, JdbcTemplate jdbc,
                     @Value("${koonj.transfer.rabbit.enabled:false}") boolean distributed) {
        this.limits = limits;
        this.locks = locks;
        this.transaction = transaction;
        this.jdbc = jdbc;
        this.distributed = distributed;
    }

    private record Cached(TransferSchedule schedule, long loadedAt) {}

    /** A connection that does not accept bulk transfers until a time. */
    record Block(UUID connectionId, Instant until, ZoneId zone) {}

    /** Permission to copy one file, held until it is released. */
    record Slot(List<UUID> connections, List<UUID> rows) {
        private static final Slot FREE = new Slot(List.of(), List.of());
    }

    static boolean applies(TransferJob job) { return job.getPriority() < JobService.INTERACTIVE; }

    private static Stream<UUID> connections(TransferJob job) {
        return Stream.of(Optional.ofNullable(job.getSourceConnectionId()), Optional.ofNullable(job.getTargetConnectionId()))
                .flatMap(Optional::stream).distinct();
    }

    private TransferSchedule schedule(UUID connectionId) {
        var cached = schedules.get(connectionId);
        long now = System.nanoTime();
        if (cached == null || now - cached.loadedAt() > CACHE_NANOS) {
            cached = new Cached(limits.findById(connectionId)
                    .map(found -> TransferSchedule.parse(found.getZone(), found.getWindows())).orElse(null), now);
            schedules.put(connectionId, cached);
        }
        return cached.schedule();
    }

    /** Applies an edit at once in this process. */
    void reload(UUID connectionId) { schedules.remove(connectionId); }

    /** The connection that blocks a job for longest, or {@code null}. */
    Block blocked(TransferJob job) {
        if (!applies(job)) return null;
        Instant now = Instant.now();
        Block longest = null;
        for (UUID id : connections(job).toList()) {
            var schedule = schedule(id);
            if (schedule == null || !schedule.at(now).blocked()) continue;
            Instant until = schedule.blockedUntil(now);
            if (longest == null || until.isAfter(longest.until())) longest = new Block(id, until, schedule.zone());
        }
        return longest;
    }

    /** Takes a place for one file on both connections, or returns {@code null} when either is full. */
    Slot acquire(TransferJob job) {
        if (!applies(job)) return Slot.FREE;
        // Counted outside the windows too, so that a window knows what is running when it starts.
        var counted = connections(job).filter(id -> {
            var schedule = schedule(id);
            return schedule != null && schedule.limitsFiles();
        }).toList();
        if (counted.isEmpty()) return Slot.FREE;
        Instant now = Instant.now();
        var allowed = new HashMap<UUID, Integer>();
        for (UUID id : counted) {
            var schedule = schedule(id);
            Integer maxFiles = schedule == null ? null : schedule.at(now).maxFiles();
            if (maxFiles != null) allowed.put(id, maxFiles);
        }
        if (distributed) return acquireShared(job, counted, allowed, now);
        synchronized (files) {
            if (allowed.entrySet().stream().anyMatch(limit -> files.getOrDefault(limit.getKey(), 0) >= limit.getValue())) return null;
            counted.forEach(id -> files.merge(id, 1, Integer::sum));
        }
        return new Slot(counted, List.of());
    }

    private Slot acquireShared(TransferJob job, List<UUID> counted, Map<UUID, Integer> allowed, Instant now) {
        return transaction.execute(status -> {
            locks.acquire(counted.stream().map(id -> "transfer-files:" + id).toList());
            for (UUID id : counted) {
                jdbc.update("""
                        delete from transfer_file_slots s where s.connection_id = ?
                            and not exists (select 1 from transfer_jobs j where j.worker_attempt = s.worker_attempt)
                        """, id);
                Integer limit = allowed.get(id);
                if (limit == null) continue;
                Integer running = jdbc.queryForObject("""
                        select count(*) from transfer_file_slots s join transfer_jobs j on j.worker_attempt = s.worker_attempt
                        where s.connection_id = ? and j.worker_heartbeat > ?
                        """, Integer.class, id, Timestamp.from(now.minus(LIVE)));
                if (running != null && running >= limit) return null;
            }
            var rows = new ArrayList<UUID>();
            for (UUID id : counted) {
                UUID row = UUID.randomUUID();
                jdbc.update("insert into transfer_file_slots (id, connection_id, worker_attempt) values (?, ?, ?)",
                        row, id, job.getWorkerAttempt());
                rows.add(row);
            }
            return new Slot(counted, rows);
        });
    }

    void release(Slot slot) {
        if (slot.connections().isEmpty()) return;
        if (!distributed) {
            synchronized (files) {
                slot.connections().forEach(id -> files.computeIfPresent(id, (ignored, count) -> count > 1 ? count - 1 : null));
            }
            return;
        }
        try {
            slot.rows().forEach(row -> jdbc.update("delete from transfer_file_slots where id = ?", row));
        } catch (DataAccessException failure) {
            // The slot stops counting when the job's attempt ends.
            LOG.warn("Could not release a transfer file slot", failure);
        }
    }

    /**
     * Pays for bytes that were moved, and waits until they fit into the connection's bandwidth.
     *
     * @param last pay even for a small amount, because nothing follows
     * @return the bytes still to be paid for
     */
    long charge(UUID connectionId, long bytes, boolean last) throws IOException {
        var schedule = schedule(connectionId);
        Long rate = schedule == null ? null : schedule.at(Instant.now()).bytesPerSecond();
        if (rate == null || bytes == 0) return 0;
        if (!last && bytes < Math.clamp(rate / 10, MIN_CHARGE, MAX_CHARGE)) return bytes;
        double seconds = (double) bytes / rate;
        long wait = distributed ? reserveShared(connectionId, seconds) : reserve(connectionId, seconds);
        try {
            if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while waiting for bandwidth");
        }
        return 0;
    }

    private long reserve(UUID connectionId, double seconds) {
        synchronized (nextFree) {
            long now = System.nanoTime();
            Long previous = nextFree.get(connectionId);
            long next = (previous == null || previous - now < 0 ? now : previous) + (long) (seconds * 1e9);
            nextFree.put(connectionId, next);
            return next - now;
        }
    }

    private long reserveShared(UUID connectionId, double seconds) {
        // The database's clock, because the clocks of workers can differ.
        Double wait = jdbc.queryForObject("""
                insert into transfer_bandwidth as b (connection_id, next_free)
                values (?, clock_timestamp() + make_interval(secs => ?))
                on conflict (connection_id) do update
                    set next_free = greatest(b.next_free, clock_timestamp()) + make_interval(secs => ?)
                returning extract(epoch from b.next_free - clock_timestamp())::double precision
                """, Double.class, connectionId, seconds, seconds);
        return wait == null ? 0 : (long) (wait * 1e9);
    }

    /** Forgets a deleted connection. Its slots go with the jobs that hold them. */
    void remove(UUID connectionId) {
        limits.deleteById(connectionId);
        jdbc.update("delete from transfer_bandwidth where connection_id = ?", connectionId);
        jdbc.update("delete from transfer_file_slots where connection_id = ?", connectionId);
        reload(connectionId);
    }
}
