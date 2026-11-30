package uk.appsthatmatter.koonj.server.service;

import java.util.ArrayList;
import java.util.List;

/** Counts the transfer items a job still has to process without transferring or recording anything. */
final class TransferCount implements TransferSink {
    private static final int LOOKUP_BATCH = 64;
    private final JobService.HandledPaths handled;
    private final List<String> paths = new ArrayList<>(LOOKUP_BATCH);
    private final List<Long> sizes = new ArrayList<>(LOOKUP_BATCH);
    private int files;
    private long bytes;

    TransferCount(JobService.HandledPaths handled) {
        this.handled = handled;
    }

    @Override
    public void add(String path, long size, TransferBatch.Transfer transfer) {
        paths.add(path);
        sizes.add(size);
        if (paths.size() == LOOKUP_BATCH) flush();
    }

    @Override
    public void selectionFailed(String path, String reason) {
        files++;
    }

    void flush() {
        if (paths.isEmpty()) return;
        var done = handled.previouslyHandled(paths);
        for (int i = 0; i < paths.size(); i++) {
            if (done.contains(paths.get(i))) continue;
            files++;
            bytes += sizes.get(i);
        }
        paths.clear();
        sizes.clear();
    }

    int files() { return files; }

    long bytes() { return bytes; }
}
