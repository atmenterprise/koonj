package uk.appsthatmatter.koonj.server.entity;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** @param unused set when the files were selected by age: the job skips the ones used since. Otherwise {@code null}.
 *  @param compression packs each selected file or folder into one file before archiving, or {@code null}
 *  @param extract unpacks recalled files that Koonj packed */
public record TransferPlan(String storageClass, List<String> sourcePaths, List<String> targetFolders,
                           Map<String, String> restorePaths, Set<String> exactPaths, UUID interactiveFileId, Unused unused,
                           Compression compression, boolean extract) {
    public TransferPlan(String storageClass, List<String> sourcePaths, List<String> targetFolders, Map<String, String> restorePaths,
                        Set<String> exactPaths, UUID interactiveFileId, Unused unused) {
        this(storageClass, sourcePaths, targetFolders, restorePaths, exactPaths, interactiveFileId, unused, null, false);
    }

    /** Files neither modified nor, unless {@code modifiedOnly}, read after {@code since}. */
    public record Unused(Instant since, boolean modifiedOnly) {}
}
