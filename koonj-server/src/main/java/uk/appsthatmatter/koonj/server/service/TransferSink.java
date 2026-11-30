package uk.appsthatmatter.koonj.server.service;

/** Receives the items of a transfer selection, either to count them or to transfer them. */
interface TransferSink {
    void add(String path, long size, TransferBatch.Transfer transfer);

    void selectionFailed(String path, String reason);
}
