package uk.appsthatmatter.koonj.server.connector;

import uk.appsthatmatter.koonj.server.entity.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * A file, folder or link as Koonj catalogs it. {@code storageClass} is the provider's own class name, such as
 * {@code GLACIER} or {@code Archive}; {@code tier} is its portable tier, or {@code null} when unknown.
 * {@code lastAccessedAt} is {@code null} when the storage does not report it. Koonj's own reads can change it, so compare
 * entries with {@link #samePhysical}, not {@code equals}, to find out whether a file changed.
 */
public record ScannedFileInfo(String relativePath, long sizeBytes, Instant lastModifiedAt, String storageClass,
                              EntryType entryType, String symlinkTarget, StorageTier tier, Instant lastAccessedAt) {
    public ScannedFileInfo {
        // PostgreSQL timestamps are stored at microsecond precision.
        if (lastModifiedAt != null) lastModifiedAt = lastModifiedAt.truncatedTo(ChronoUnit.MICROS);
        if (lastAccessedAt != null) lastAccessedAt = lastAccessedAt.truncatedTo(ChronoUnit.MICROS);
    }

    public ScannedFileInfo(String relativePath, long sizeBytes, Instant lastModifiedAt, String storageClass,
                           EntryType entryType, String symlinkTarget, StorageTier tier) {
        this(relativePath, sizeBytes, lastModifiedAt, storageClass, entryType, symlinkTarget, tier, null);
    }

    public ScannedFileInfo(String relativePath, long sizeBytes, Instant lastModifiedAt, String storageClass,
                           EntryType entryType, String symlinkTarget) {
        this(relativePath, sizeBytes, lastModifiedAt, storageClass, entryType, symlinkTarget, null, null);
    }

    public ScannedFileInfo(String path, long size, Instant modified, String storageClass) {
        this(path, size, modified, storageClass, EntryType.FILE, null);
    }

    /**
     * The same content: equal apart from the storage class and tier, which providers may report differently between
     * listings and lookups, and the access time, which reading the file changes.
     */
    public boolean samePhysical(ScannedFileInfo other) {
        return other != null && relativePath.equals(other.relativePath) && sizeBytes == other.sizeBytes
                && java.util.Objects.equals(lastModifiedAt, other.lastModifiedAt)
                && entryType == other.entryType && java.util.Objects.equals(symlinkTarget, other.symlinkTarget);
    }
}
