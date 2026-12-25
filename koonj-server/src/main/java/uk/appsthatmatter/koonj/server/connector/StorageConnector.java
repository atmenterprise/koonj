package uk.appsthatmatter.koonj.server.connector;

import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorCapabilities;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Koonj's view of the connector serving a storage connection. Each call leases the connection's open connector
 * from the {@code ConnectorRegistry}, so a connection that changes, or a connector that is upgraded, never affects
 * a call already running. Streams hold their lease until they are closed.
 */
public interface StorageConnector {
    ConnectorDescriptor descriptor();

    default ConnectorCapabilities capabilities() { return descriptor().capabilities(); }

    /** Archive copies files to this storage. */
    default boolean archiveTarget() { return capabilities().archiveTarget(); }

    /** Archive reads files from this storage and may replace them with stubs. */
    default boolean archiveSource() { return capabilities().archiveSource() && capabilities().stub() != StubStrategy.NONE; }

    StorageLocation location(StorageConnection config) throws IOException;

    Optional<Instant> requestColdRestore(StorageConnection config, String key) throws IOException;

    void checkConnectivity(StorageConnection config) throws IOException;

    Optional<StorageCapacity> capacity(StorageConnection config) throws IOException;

    /** Checks read access, and write access unless the connection is a source only. */
    void testConnection(StorageConnection config) throws IOException;

    /** As {@link #testConnection(StorageConnection)}, with credentials that are not saved yet. */
    void testConnection(StorageConnection config, CredentialMaterial credentials) throws IOException;

    void visitFiles(StorageConnection config, String subPath, Consumer<ScannedFileInfo> visitor) throws IOException;

    /** Visits the contents of {@code folder}, given with a trailing {@code /}, or everything when empty. */
    void visitFolderFiles(StorageConnection config, String folder, Consumer<ScannedFileInfo> visitor) throws IOException;

    default List<ScannedFileInfo> listFiles(StorageConnection config, String subPath) throws IOException {
        var files = new ArrayList<ScannedFileInfo>();
        visitFiles(config, subPath, files::add);
        return files;
    }

    Optional<ScannedFileInfo> statFile(StorageConnection config, String path) throws IOException;

    FileAttributes fileAttributes(StorageConnection config, String relativePath) throws IOException;

    List<ProviderChecksum> providerChecksums(StorageConnection config, String relativePath) throws IOException;

    InputStream openReadStream(StorageConnection config, String relativePath) throws IOException;

    InputStream openTransferStream(StorageConnection config, String relativePath, long size) throws IOException;

    /**
     * Writes exactly {@code contentLength} bytes. {@code storageClass} is a tier ({@code HOT}, {@code COOL},
     * {@code COLD}, {@code ARCHIVE}), a provider class such as {@code STANDARD_IA}, or {@code null} for the default.
     */
    void writeStream(StorageConnection config, String relativePath, InputStream dataStream,
                     long contentLength, String storageClass) throws IOException;

    /** Replaces the file with a stub pointing at {@code targetReference}, then commits; rolls back on failure. */
    void replaceWithSymlink(StorageConnection config, String relativePath, String targetReference,
                            RestoreCommit commit) throws IOException;

    void restore(StorageConnection config, String relativePath, InputStream stream,
                 long contentLength, RestoreCommit commit) throws IOException;

    void deleteFile(StorageConnection config, String relativePath) throws IOException;

    /** Deletes a directory without content. Returns false when it was kept or the connector cannot delete directories. */
    boolean deleteEmptyDirectory(StorageConnection config, String relativePath) throws IOException;

    @FunctionalInterface
    interface RestoreCommit {
        void run() throws IOException;
    }
}
