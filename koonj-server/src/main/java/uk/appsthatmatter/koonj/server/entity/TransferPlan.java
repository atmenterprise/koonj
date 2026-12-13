package uk.appsthatmatter.koonj.server.entity;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** @param unused set when the files were selected by age: the job skips the ones used since. Otherwise {@code null}. */
public record TransferPlan(String storageClass, List<String> sourcePaths, List<String> targetFolders,
                           Map<String, String> restorePaths, Set<String> exactPaths, UUID interactiveFileId, Unused unused) {
    /** Files neither modified nor, unless {@code modifiedOnly}, read after {@code since}. */
    public record Unused(Instant since, boolean modifiedOnly) {}
}
