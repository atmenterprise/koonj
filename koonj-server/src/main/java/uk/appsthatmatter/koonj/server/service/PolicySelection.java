package uk.appsthatmatter.koonj.server.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;
import uk.appsthatmatter.koonj.server.connector.StoragePaths;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.Totals;
import uk.appsthatmatter.koonj.server.entity.EntryType;
import uk.appsthatmatter.koonj.server.entity.FileMetadata;
import uk.appsthatmatter.koonj.server.entity.FileMovement;
import uk.appsthatmatter.koonj.server.entity.PolicyDefinition;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.koonj.server.entity.StorageState;
import uk.appsthatmatter.koonj.server.security.ProjectScope;
import uk.appsthatmatter.koonj.server.service.StorageInsightsService.FileFilter;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Finds the files a policy applies to: archivable files of a source, or links on a source to archived files. */
@Component
class PolicySelection {
    static final int BATCH_FILES = StorageInsightsService.MAX_ARCHIVE_FILES;
    private final EntityManager entities;
    private final StorageInsightsService insights;
    private final ConnectionService connections;

    PolicySelection(EntityManager entities, StorageInsightsService insights, ConnectionService connections) {
        this.entities = entities;
        this.insights = insights;
        this.connections = connections;
    }

    /** The place of a file in the order that batches are taken in: largest first, then by ID. */
    record Cursor(long sizeBytes, UUID id) {}

    /** @param key the file's path in the archive, or {@code null} for a link that cannot be recalled */
    record Item(UUID id, String key, String path, long sizeBytes) {}

    /**
     * @param paths where each file belongs on the mounted storage, by its archive key
     * @param last the last file looked at, or {@code null} when none was left
     */
    record Batch(Map<String, String> paths, List<Item> items, Totals totals, Cursor last) {}

    Totals matching(PolicyDefinition policy, Instant asOf) {
        return policy.archives() ? sourceTotals(policy, archivable(policy, asOf)
                .and(Specification.not(StorageInsightsService.belongsToAnotherSource(policy.targetConnectionId())))) : linkTotals(policy, asOf);
    }

    /** Files left out because their path in the archive holds a file of another source. */
    Totals blocked(PolicyDefinition policy, Instant asOf) {
        return policy.archives() ? sourceTotals(policy, archivable(policy, asOf)
                .and(StorageInsightsService.belongsToAnotherSource(policy.targetConnectionId()))) : Totals.NONE;
    }

    private Totals sourceTotals(PolicyDefinition policy, Specification<FileMetadata> matches) {
        return insights.totals(matches).getOrDefault(policy.sourceConnectionId(), Totals.NONE);
    }

    /** The next files after a cursor that fit into the limits. A larger file is passed over for the smaller ones after it. */
    Batch next(PolicyDefinition policy, Instant asOf, Cursor after, long maxFiles, long maxBytes) {
        var paths = new LinkedHashMap<String, String>();
        var items = new ArrayList<Item>();
        long limit = Math.min(maxFiles, BATCH_FILES);
        long left = maxBytes;
        long bytes = 0;
        Cursor last = after;
        List<Item> page;
        do {
            page = policy.archives() ? files(policy, asOf, last, left) : links(policy, asOf, last, left);
            for (Item item : page) {
                if (items.size() >= limit) break;
                last = new Cursor(item.sizeBytes(), item.id());
                if (item.key() == null || item.sizeBytes() > left || paths.putIfAbsent(item.key(), item.path()) != null) continue;
                items.add(item);
                left -= item.sizeBytes();
                bytes += item.sizeBytes();
            }
        } while (items.size() < limit && page.size() == BATCH_FILES);
        return new Batch(paths, items, new Totals(items.size(), bytes), last);
    }

    private Specification<FileMetadata> archivable(PolicyDefinition policy, Instant asOf) {
        connections.get(policy.targetConnectionId());
        var matches = insights.matching(new FileFilter(policy.sourceConnectionId(), policy.folder(), null, null,
                policy.minAgeDays(), null, policy.basis()), asOf);
        Instant since = asOf.minus(policy.minAgeDays(), ChronoUnit.DAYS);
        return matches.and((root, query, cb) -> {
            var filters = contentFilters(policy, root.get("extension"), root.get("sizeBytes"), cb);
            // A recalled file keeps its old dates. Someone wanted it back, so it counts as used on the day it returned.
            var recall = query.subquery(Integer.class);
            var movement = recall.from(FileMovement.class);
            filters.add(cb.not(cb.exists(recall.select(cb.literal(1)).where(
                    cb.equal(movement.get("targetConnectionId"), policy.sourceConnectionId()),
                    cb.equal(movement.get("targetPath"), root.get("relativePath")),
                    cb.equal(movement.get("operation"), FileMovement.Operation.RECALL),
                    cb.equal(movement.get("outcome"), FileMovement.Outcome.VERIFIED),
                    cb.greaterThan(movement.<Instant>get("recordedAt"), since)))));
            return cb.and(filters.toArray(Predicate[]::new));
        });
    }

    private static List<Predicate> contentFilters(PolicyDefinition policy, Expression<String> extension, Expression<Long> size, CriteriaBuilder cb) {
        var filters = new ArrayList<Predicate>();
        if (!policy.categories().isEmpty()) {
            filters.add(cb.or(policy.categories().stream()
                    .map(category -> StorageInsightsService.inCategory(category, extension, cb)).toArray(Predicate[]::new)));
        }
        if (policy.minBytes() != null) filters.add(cb.greaterThanOrEqualTo(size, policy.minBytes()));
        if (policy.maxBytes() != null) filters.add(cb.lessThanOrEqualTo(size, policy.maxBytes()));
        return filters;
    }

    private List<Item> files(PolicyDefinition policy, Instant asOf, Cursor after, long largest) {
        var matches = archivable(policy, asOf)
                .and(Specification.not(StorageInsightsService.belongsToAnotherSource(policy.targetConnectionId())))
                .and((root, query, cb) -> cb.lessThanOrEqualTo(root.get("sizeBytes"), largest));
        if (after != null) matches = matches.and(StorageInsightsService.listedAfter(after.sizeBytes(), after.id()));
        var cb = entities.getCriteriaBuilder();
        var query = cb.createTupleQuery();
        var root = query.from(FileMetadata.class);
        query.multiselect(root.get("id"), root.get("relativePath"), root.get("sizeBytes")).where(matches.toPredicate(root, query, cb))
                .orderBy(cb.desc(root.get("sizeBytes")), cb.asc(root.get("id")));
        return entities.createQuery(query).setMaxResults(BATCH_FILES).getResultList().stream()
                .map(row -> new Item(row.get(0, UUID.class), row.get(1, String.class), row.get(1, String.class), row.get(2, Long.class))).toList();
    }

    /** Links carry no file type and only their own size, so both come from the object they lead to. */
    private List<Predicate> recallable(PolicyDefinition policy, Instant asOf, CriteriaBuilder cb, Root<FileMetadata> link, Root<FileMetadata> object) {
        connections.get(policy.sourceConnectionId());
        connections.get(policy.targetConnectionId());
        var filters = contentFilters(policy, object.get("extension"), object.get("sizeBytes"), cb);
        filters.add(cb.equal(link.get("connection").get("projectId"), ProjectScope.id()));
        filters.add(cb.equal(link.get("connection").get("id"), policy.targetConnectionId()));
        filters.add(cb.equal(link.get("targetConnection").get("id"), policy.sourceConnectionId()));
        filters.add(cb.equal(link.get("entryType"), EntryType.SYMLINK));
        filters.add(cb.like(link.get("relativePath"), StoragePaths.below(policy.folder()), '!'));
        filters.add(cb.equal(object.get("connection").get("id"), policy.sourceConnectionId()));
        filters.add(cb.equal(object.get("relativePath"), link.get("s3Key")));
        filters.add(cb.equal(object.get("entryType"), EntryType.FILE));
        filters.add(cb.notEqual(object.get("storageState"), StorageState.PURGED_LOCAL));
        var archivedAt = link.<Instant>get("archivedAt");
        if (policy.minAgeDays() != null) filters.add(cb.lessThanOrEqualTo(archivedAt, asOf.minus(policy.minAgeDays(), ChronoUnit.DAYS)));
        if (policy.maxAgeDays() != null) filters.add(cb.greaterThanOrEqualTo(archivedAt, asOf.minus(policy.maxAgeDays(), ChronoUnit.DAYS)));
        return filters;
    }

    private Totals linkTotals(PolicyDefinition policy, Instant asOf) {
        var cb = entities.getCriteriaBuilder();
        var query = cb.createTupleQuery();
        var link = query.from(FileMetadata.class);
        var object = query.from(FileMetadata.class);
        query.multiselect(cb.count(link), cb.coalesce(cb.sum(object.<Long>get("sizeBytes")), 0L))
                .where(recallable(policy, asOf, cb, link, object).toArray(Predicate[]::new));
        var row = entities.createQuery(query).getSingleResult();
        return new Totals(row.get(0, Long.class), row.get(1, Long.class));
    }

    private List<Item> links(PolicyDefinition policy, Instant asOf, Cursor after, long largest) {
        StorageConnection archive = connections.get(policy.sourceConnectionId());
        var cb = entities.getCriteriaBuilder();
        CriteriaQuery<jakarta.persistence.Tuple> query = cb.createTupleQuery();
        var link = query.from(FileMetadata.class);
        var object = query.from(FileMetadata.class);
        var size = object.<Long>get("sizeBytes");
        var filters = recallable(policy, asOf, cb, link, object);
        filters.add(cb.lessThanOrEqualTo(size, largest));
        if (after != null) {
            filters.add(cb.or(cb.lessThan(size, after.sizeBytes()),
                    cb.and(cb.equal(size, after.sizeBytes()), cb.greaterThan(link.<UUID>get("id"), after.id()))));
        }
        query.multiselect(link.get("id"), link.get("s3Key"), link.get("relativePath"), size, link.get("symlinkTarget"))
                .where(filters.toArray(Predicate[]::new)).orderBy(cb.desc(size), cb.asc(link.get("id")));
        return entities.createQuery(query).setMaxResults(BATCH_FILES).getResultList().stream().map(row -> {
            UUID id = row.get(0, UUID.class);
            return new Item(id, recallKey(archive, id, row.get(4, String.class), row.get(1, String.class)), row.get(2, String.class),
                    row.get(3, Long.class));
        }).toList();
    }

    /** One unusable link, such as a copy of another, must not stop the rest of its batch. */
    private static String recallKey(StorageConnection archive, UUID id, String reference, String objectKey) {
        try {
            return FileTransferService.recallKey(archive, id, archive.getId(), reference, objectKey);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
