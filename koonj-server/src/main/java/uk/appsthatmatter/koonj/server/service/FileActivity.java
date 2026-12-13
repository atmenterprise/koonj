package uk.appsthatmatter.koonj.server.service;

import org.springframework.data.jpa.domain.Specification;
import uk.appsthatmatter.koonj.server.connector.ScannedFileInfo;
import uk.appsthatmatter.koonj.server.entity.FileMetadata;
import uk.appsthatmatter.koonj.server.entity.TransferPlan;

import java.time.Instant;

/** The time a file's age is measured from. Files without a modification time have no age under either basis. */
public enum FileActivity {
    /** The later of the last modification and, where the storage reports it, the last access. */
    ACTIVITY,
    /** The last modification only. */
    MODIFIED;

    /** The last activity of a file, or {@code null} when it has no modification time. */
    public static Instant of(Instant modified, Instant accessed) {
        return modified != null && accessed != null && accessed.isAfter(modified) ? accessed : modified;
    }

    /** Whether a file was used after the limit. A read of Koonj's own, which {@code known} remembers, does not count. */
    static boolean usedSince(TransferPlan.Unused unused, ScannedFileInfo found, FileMetadata known) {
        Instant accessed = found.lastAccessedAt();
        if (accessed != null && accessed.equals(known.getKoonjAccessedAt())) accessed = known.getLastAccessedAt();
        Instant last = unused.modifiedOnly() ? found.lastModifiedAt() : of(found.lastModifiedAt(), accessed);
        return last == null || last.isAfter(unused.since());
    }

    Specification<FileMetadata> after(Instant time) {
        return (root, query, cb) -> {
            var modified = cb.greaterThan(root.get("lastModifiedAt"), time);
            return this == MODIFIED ? modified
                    : cb.or(modified, cb.and(cb.isNotNull(root.get("lastModifiedAt")), cb.greaterThan(root.get("lastAccessedAt"), time)));
        };
    }

    Specification<FileMetadata> through(Instant time) {
        return (root, query, cb) -> {
            var modified = cb.lessThanOrEqualTo(root.get("lastModifiedAt"), time);
            return this == MODIFIED ? modified : cb.and(modified,
                    cb.or(cb.isNull(root.get("lastAccessedAt")), cb.lessThanOrEqualTo(root.get("lastAccessedAt"), time)));
        };
    }
}
