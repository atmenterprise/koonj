package uk.appsthatmatter.koonj.server.service;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import uk.appsthatmatter.koonj.server.dto.FileResponse;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.AccessTimeStatus;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.AccessTimes;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.AgeBucket;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.Heatmap;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.QuickWin;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.Row;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.Summary;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.Totals;
import uk.appsthatmatter.koonj.server.dto.PageResponse;
import uk.appsthatmatter.koonj.server.entity.EntryType;
import uk.appsthatmatter.koonj.server.entity.FileCategory;
import uk.appsthatmatter.koonj.server.entity.FileMetadata;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.koonj.server.entity.StorageRole;
import uk.appsthatmatter.koonj.server.entity.StorageState;
import uk.appsthatmatter.koonj.server.repository.FileMetadataRepository;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Finds cold and stale files that could be archived. Files are aged by their last activity, the same basis as the
 * temperature policy, or by their last modification where access times are unreliable. Totals are aggregated in the database because a catalog can hold millions of entries.
 */
@Service
public class StorageInsightsService {
    /** Files that are still only on the source. A failed transfer leaves the file in place, so it can be archived again. */
    private static final List<StorageState> CANDIDATES = List.of(StorageState.LOCAL_ONLY, StorageState.FAILED);
    private static final List<Integer> AGE_STEPS = List.of(90, 180, 365);
    private static final int UNDATED = -1;
    /** The age steps, both temperature thresholds and the stale period. */
    private static final int MAX_AGE_LIMITS = 6;
    private static final OffsetDateTime NEVER = OffsetDateTime.of(1, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);
    private static final int SHOWN_EXTENSIONS = 3;

    /**
     * Buckets are computed in a subquery so that the bound dates are not repeated in the grouping. Size limits match
     * {@link SizeBand}. Objects in an archive bucket ({@code ARCHIVED}) are copies, not source data.
     */
    private static final String GROUPS = """
            select connection_id, extension, age, size_band, storage_state, count(*) as files, sum(size_bytes) as bytes,
                count(last_accessed_at) as accessed
            from (
                select f.connection_id, f.extension, f.storage_state, f.size_bytes, f.last_accessed_at,
                    case when f.active_at is null then -1 when f.active_at <= ? then 6 when f.active_at <= ? then 5
                        when f.active_at <= ? then 4 when f.active_at <= ? then 3 when f.active_at <= ? then 2
                        when f.active_at <= ? then 1 else 0 end as age,
                    case when f.size_bytes >= 10000000000 then 'OVER_10_GB' when f.size_bytes >= 1000000000 then 'UNDER_10_GB'
                        when f.size_bytes >= 100000000 then 'UNDER_1_GB' when f.size_bytes >= 1000000 then 'UNDER_100_MB'
                        else 'UNDER_1_MB' end as size_band
                from (
                    select m.source_connection_id as connection_id, m.extension, m.storage_state, m.size_bytes, m.last_accessed_at,
                        case when ? and m.last_accessed_at > m.last_modified_at then m.last_accessed_at
                            else m.last_modified_at end as active_at
                    from file_metadata m join storage_connections c on c.id = m.source_connection_id
                    where c.project_id = ? and c.active = true and c.role <> 'TARGET' and m.entry_type = 'FILE'
                        and m.storage_state not in ('PURGED_LOCAL', 'ARCHIVED') and (? or c.id = ?)
                ) f
            ) bucketed
            group by connection_id, extension, age, size_band, storage_state
            """;

    /** Files by the day they were last accessed. A file is read when that happened well after it was written. */
    private static final String ACCESS_DAYS = """
            select m.source_connection_id as connection_id, cast(m.last_accessed_at as date) as accessed_on, count(*) as files,
                sum(case when m.last_accessed_at > m.last_modified_at + interval '1' hour then 1 else 0 end) as files_read
            from file_metadata m join storage_connections c on c.id = m.source_connection_id
            where c.project_id = ? and c.active = true and c.role <> 'TARGET' and m.entry_type = 'FILE'
                and m.storage_state not in ('PURGED_LOCAL', 'ARCHIVED')
            group by m.source_connection_id, cast(m.last_accessed_at as date)
            """;
    /** Too few files say nothing about how a storage records access. */
    private static final int MIN_ACCESS_SAMPLE = 100;
    private static final int RECENT_READ_DAYS = 30;
    private static final double BULK_READ_SHARE = 0.9;

    public enum Dimension { TYPE, SIZE, LOCATION }

    private record Group(UUID connectionId, String extension, int age, SizeBand size, StorageState state, Totals totals,
                         long accessTimed) {
        boolean candidate() { return CANDIDATES.contains(state); }
    }

    private final JdbcTemplate jdbc;
    private final FileMetadataRepository files;
    private final StorageConnectionRepository storage;
    private final ConnectionService connections;
    private final TemperaturePolicyService policy;

    public StorageInsightsService(JdbcTemplate jdbc, FileMetadataRepository files, StorageConnectionRepository storage,
                                  ConnectionService connections, TemperaturePolicyService policy) {
        this.jdbc = jdbc;
        this.files = files;
        this.storage = storage;
        this.connections = connections;
        this.policy = policy;
    }

    public Summary summary(UUID connectionId, int staleDays, FileActivity basis) {
        Totals source = Totals.NONE;
        Totals stale = Totals.NONE;
        Totals copies = Totals.NONE;
        Totals undated = Totals.NONE;
        long unclassified = 0;
        long accessTimed = 0;
        var byType = new EnumMap<FileCategory, Map<String, Totals>>(FileCategory.class);
        // A single boundary separates recent files (0) from stale ones (1).
        for (Group group : groups(connectionId, List.of(staleDays), basis)) {
            source = source.plus(group.totals());
            if (group.state() == StorageState.ARCHIVED_COPY) copies = copies.plus(group.totals());
            if (!group.candidate()) continue;
            if (group.extension() == null) unclassified += group.totals().fileCount();
            accessTimed += group.accessTimed();
            if (group.age() == UNDATED) undated = undated.plus(group.totals());
            if (group.age() != 1) continue;
            stale = stale.plus(group.totals());
            byType.computeIfAbsent(FileCategory.of(group.extension()), type -> new HashMap<>())
                    .merge(group.extension() == null ? "" : group.extension(), group.totals(), Totals::plus);
        }
        var quickWins = byType.entrySet().stream().map(entry -> quickWin(entry.getKey(), entry.getValue()))
                .filter(win -> win.totals().sizeBytes() > 0)
                .sorted(Comparator.comparingLong((QuickWin win) -> win.totals().sizeBytes()).reversed()).toList();
        return new Summary(staleDays, source, stale, copies, undated, basis == FileActivity.MODIFIED ? 0 : accessTimed,
                unclassified, quickWins);
    }

    private static QuickWin quickWin(FileCategory category, Map<String, Totals> byExtension) {
        var named = byExtension.entrySet().stream().filter(entry -> !entry.getKey().isEmpty())
                .sorted(Comparator.comparingLong((Map.Entry<String, Totals> entry) -> entry.getValue().sizeBytes()).reversed()
                        .thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey).toList();
        return new QuickWin(category, named.stream().limit(SHOWN_EXTENSIONS).toList(), named.size(),
                byExtension.values().stream().reduce(Totals.NONE, Totals::plus));
    }

    public Heatmap heatmap(UUID connectionId, int staleDays, FileActivity basis, Dimension dimension) {
        var thresholds = policy.current();
        var boundaries = new TreeSet<>(AGE_STEPS);
        boundaries.addAll(List.of(thresholds.hotDays(), thresholds.coldDays(), staleDays));
        var limits = List.copyOf(boundaries);
        var buckets = new ArrayList<AgeBucket>();
        for (int index = 0; index <= limits.size(); index++) {
            int from = index == 0 ? 0 : limits.get(index - 1);
            buckets.add(new AgeBucket(from, index == limits.size() ? null : limits.get(index), thresholds.at(from)));
        }

        Map<String, String> labels = labels(connectionId, dimension);
        var cells = new HashMap<String, Totals[]>();
        for (Group group : groups(connectionId, limits, basis)) {
            if (!group.candidate() || group.age() == UNDATED) continue;
            String key = switch (dimension) {
                case TYPE -> FileCategory.of(group.extension()).name();
                case SIZE -> group.size().name();
                case LOCATION -> group.connectionId().toString();
            };
            Totals[] row = cells.computeIfAbsent(key, ignored -> {
                var empty = new Totals[buckets.size()];
                Arrays.fill(empty, Totals.NONE);
                return empty;
            });
            row[group.age()] = row[group.age()].plus(group.totals());
        }
        var rows = labels.entrySet().stream().filter(label -> cells.containsKey(label.getKey()))
                .map(label -> new Row(label.getKey(), label.getValue(), List.of(cells.get(label.getKey())))).toList();
        return new Heatmap(staleDays, buckets, rows);
    }

    /** Row labels by key, in display order. */
    private Map<String, String> labels(UUID connectionId, Dimension dimension) {
        var labels = new LinkedHashMap<String, String>();
        switch (dimension) {
            case TYPE -> {
                for (var category : FileCategory.values()) {
                    labels.put(category.name(), category.name().charAt(0) + category.name().substring(1).toLowerCase(java.util.Locale.ROOT));
                }
            }
            case SIZE -> { for (var band : SizeBand.values()) labels.put(band.name(), band.label); }
            case LOCATION -> storage.findByProjectIdOrderByNameAsc(ProjectScope.id()).stream()
                    .filter(location -> connectionId == null || location.getId().equals(connectionId))
                    .forEach(location -> labels.put(location.getId().toString(), location.getName()));
        }
        return labels;
    }

    public record FileFilter(UUID connectionId, FileCategory category, SizeBand sizeBand, Integer minAgeDays, Integer maxAgeDays,
                             FileActivity basis) {}

    /** The files behind a heatmap cell or quick win, largest first. */
    public PageResponse<FileResponse> files(FileFilter filter, int page, int size) {
        UUID projectId = ProjectScope.id();
        if (filter.connectionId() != null) connections.get(filter.connectionId());
        Instant now = Instant.now();
        Specification<FileMetadata> matches = (root, query, cb) -> {
            var connection = root.<StorageConnection>get("connection");
            return cb.and(cb.equal(connection.get("projectId"), projectId), cb.isTrue(connection.get("active")),
                    cb.notEqual(connection.get("role"), StorageRole.TARGET), cb.equal(root.get("entryType"), EntryType.FILE),
                    root.get("storageState").in(CANDIDATES), cb.isNotNull(root.get("lastModifiedAt")));
        };
        if (filter.connectionId() != null) {
            matches = matches.and((root, query, cb) -> cb.equal(root.get("connection").get("id"), filter.connectionId()));
        }
        if (filter.category() != null) {
            matches = matches.and((root, query, cb) -> filter.category() == FileCategory.OTHER
                    ? cb.or(cb.isNull(root.get("extension")), cb.not(root.get("extension").in(FileCategory.knownExtensions())))
                    : root.get("extension").in(filter.category().extensions()));
        }
        if (filter.sizeBand() != null) {
            matches = matches.and((root, query, cb) -> cb.and(
                    cb.greaterThanOrEqualTo(root.<Long>get("sizeBytes"), filter.sizeBand().minBytes),
                    cb.lessThan(root.<Long>get("sizeBytes"), filter.sizeBand().maxBytes)));
        }
        if (filter.minAgeDays() != null && filter.minAgeDays() > 0) {
            matches = matches.and(filter.basis().through(now.minus(filter.minAgeDays(), ChronoUnit.DAYS)));
        }
        if (filter.maxAgeDays() != null) {
            matches = matches.and(filter.basis().after(now.minus(filter.maxAgeDays(), ChronoUnit.DAYS)));
        }
        return PageResponse.from(files.findAll(matches, PageRequest.of(page, size,
                Sort.by(Sort.Order.desc("sizeBytes"), Sort.Order.asc("id")))).map(FileResponse::from));
    }

    private record AccessDay(UUID connectionId, LocalDate day, long files, long read) {}

    /** Judges each scanned source's access times, so that the console can warn where they would mislead. */
    public List<AccessTimes> accessTimes(int staleDays) {
        var days = jdbc.query(ACCESS_DAYS, (row, index) -> new AccessDay(row.getObject("connection_id", UUID.class),
                        row.getObject("accessed_on", LocalDate.class), row.getLong("files"), row.getLong("files_read")), ProjectScope.id())
                .stream().collect(Collectors.groupingBy(AccessDay::connectionId));
        return storage.findByProjectIdOrderByNameAsc(ProjectScope.id()).stream().filter(location -> days.containsKey(location.getId()))
                .map(location -> accessTimes(location, days.get(location.getId()), LocalDate.now(ZoneOffset.UTC), staleDays)).toList();
    }

    private static AccessTimes accessTimes(StorageConnection location, List<AccessDay> days, LocalDate today, int staleDays) {
        long total = days.stream().mapToLong(AccessDay::files).sum();
        var read = new TreeMap<LocalDate, Long>();
        days.stream().filter(day -> day.day() != null).forEach(day -> read.put(day.day(), day.read()));
        if (read.isEmpty()) return new AccessTimes(location.getId(), location.getName(), AccessTimeStatus.NOT_REPORTED, null);
        if (total < MIN_ACCESS_SAMPLE) return new AccessTimes(location.getId(), location.getName(), AccessTimeStatus.RECORDED, null);
        // A long read can run past midnight, so each day is counted with the next one.
        for (var day : read.tailMap(today.minusDays(staleDays)).entrySet()) {
            if (day.getValue() + read.getOrDefault(day.getKey().plusDays(1), 0L) >= total * BULK_READ_SHARE) {
                return new AccessTimes(location.getId(), location.getName(), AccessTimeStatus.BULK_READ, day.getKey());
            }
        }
        boolean recent = read.tailMap(today.minusDays(RECENT_READ_DAYS)).values().stream().anyMatch(files -> files > 0);
        return new AccessTimes(location.getId(), location.getName(),
                recent ? AccessTimeStatus.RECORDED : AccessTimeStatus.NOT_UPDATED, null);
    }

    /**
     * Totals of the regular files on the project's active sources. {@code age} counts how many of the limits a file has
     * reached, so it indexes the buckets between them.
     */
    private List<Group> groups(UUID connectionId, List<Integer> ageLimits, FileActivity basis) {
        if (connectionId != null) connections.get(connectionId);
        Instant now = Instant.now();
        var arguments = new ArrayList<Object>();
        // Oldest first: the first limit that matches is the highest one reached. Unused limits are never reached.
        for (int index = MAX_AGE_LIMITS; index > 0; index--) {
            arguments.add(index > ageLimits.size() ? NEVER : now.minus(ageLimits.get(index - 1), ChronoUnit.DAYS).atOffset(ZoneOffset.UTC));
        }
        arguments.add(basis == FileActivity.ACTIVITY);
        arguments.add(ProjectScope.id());
        arguments.add(connectionId == null);
        arguments.add(connectionId == null ? ProjectScope.id() : connectionId);
        return jdbc.query(GROUPS, (row, index) -> new Group(row.getObject("connection_id", UUID.class), row.getString("extension"),
                row.getInt("age"), SizeBand.valueOf(row.getString("size_band")), StorageState.valueOf(row.getString("storage_state")),
                new Totals(row.getLong("files"), row.getLong("bytes")), row.getLong("accessed")), arguments.toArray());
    }
}
