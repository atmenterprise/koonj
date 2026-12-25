package uk.appsthatmatter.koonj.server.connectorruntime;

import org.springframework.stereotype.Component;
import uk.appsthatmatter.koonj.server.connector.FileAttributes;
import uk.appsthatmatter.koonj.server.connector.ScannedFileInfo;
import uk.appsthatmatter.koonj.server.connector.StorageCapacity;
import uk.appsthatmatter.koonj.server.connector.StorageConnector;
import uk.appsthatmatter.koonj.server.entity.EntryType;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/** Finds the {@link StorageConnector} of a storage connection. Replaces the compiled-in connector factory. */
@Component
public class StorageConnectors {
    private static final Set<String> TIERS = Set.of("HOT", "COOL", "COLD", "ARCHIVE");
    private final ConnectorRegistry registry;

    public StorageConnectors(ConnectorRegistry registry) {
        this.registry = registry;
    }

    public StorageConnector resolve(StorageConnection connection) throws StorageException {
        return new Leased(registry.descriptor(connection));
    }

    /** {@code null} → default; tier names → tiers; anything else → a provider storage class. */
    static WriteOptions writeOptions(String storageClass) {
        if (storageClass == null || storageClass.isBlank()) return WriteOptions.DEFAULT;
        String name = storageClass.strip().toUpperCase(Locale.ROOT);
        if (TIERS.contains(name)) return WriteOptions.tier(StorageTier.valueOf(name));
        return WriteOptions.storageClass(StorageTier.HOT, name);
    }

    static ScannedFileInfo info(uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo item) {
        EntryType type = switch (item.type()) {
            case FILE -> EntryType.FILE;
            case DIRECTORY -> EntryType.DIRECTORY;
            case SYMLINK -> EntryType.SYMLINK;
        };
        return new ScannedFileInfo(item.path(), item.sizeBytes(), item.lastModifiedAt(), item.storageClass(), type,
                item.linkTarget(), item.tier(), item.lastAccessedAt());
    }

    @FunctionalInterface
    private interface Call<T> {
        T run(Connector connector) throws IOException;
    }

    private final class Leased implements StorageConnector {
        private final ConnectorDescriptor descriptor;

        Leased(ConnectorDescriptor descriptor) { this.descriptor = descriptor; }

        private <T> T call(StorageConnection config, Call<T> call) throws IOException {
            try (var lease = registry.lease(config)) {
                return call.run(lease.connector());
            }
        }

        @Override public ConnectorDescriptor descriptor() { return descriptor; }

        @Override
        public StorageLocation location(StorageConnection config) throws IOException {
            return call(config, Connector::location);
        }

        @Override
        public Optional<Instant> requestColdRestore(StorageConnection config, String key) throws IOException {
            return call(config, connector -> connector.requestColdRestore(key));
        }

        @Override
        public void checkConnectivity(StorageConnection config) throws IOException {
            call(config, connector -> { connector.checkConnectivity(); return null; });
        }

        @Override
        public Optional<StorageCapacity> capacity(StorageConnection config) throws IOException {
            return call(config, connector -> connector.capacity()
                    .map(found -> new StorageCapacity(found.totalBytes(), found.usedBytes(), found.availableBytes())));
        }

        @Override
        public void testConnection(StorageConnection config) throws IOException {
            call(config, connector -> { connector.testAccess(); return null; });
        }

        @Override
        public void testConnection(StorageConnection config, CredentialMaterial credentials) throws IOException {
            try (Connector connector = registry.openWith(config, credentials)) {
                connector.testAccess();
            }
        }

        @Override
        public void visitFiles(StorageConnection config, String subPath, Consumer<ScannedFileInfo> visitor) throws IOException {
            call(config, connector -> { connector.visitFiles(subPath, item -> visitor.accept(info(item))); return null; });
        }

        @Override
        public void visitFolderFiles(StorageConnection config, String folder, Consumer<ScannedFileInfo> visitor)
                throws IOException {
            call(config, connector -> { connector.visitFolder(folder, item -> visitor.accept(info(item))); return null; });
        }

        @Override
        public Optional<ScannedFileInfo> statFile(StorageConnection config, String path) throws IOException {
            return call(config, connector -> connector.stat(path).map(StorageConnectors::info));
        }

        @Override
        public FileAttributes fileAttributes(StorageConnection config, String relativePath) throws IOException {
            return call(config, connector -> FileAttributes.of(connector.attributes(relativePath)));
        }

        @Override
        public List<ProviderChecksum> providerChecksums(StorageConnection config, String relativePath) throws IOException {
            return call(config, connector -> connector.providerChecksums(relativePath));
        }

        @Override
        public InputStream openReadStream(StorageConnection config, String relativePath) throws IOException {
            return openTransferStream(config, relativePath, -1);
        }

        @Override
        public InputStream openTransferStream(StorageConnection config, String relativePath, long size) throws IOException {
            var lease = registry.lease(config);
            try {
                InputStream stream = lease.connector().openRead(relativePath, size);
                // The connector stays open until the stream is closed.
                return new FilterInputStream(stream) {
                    @Override
                    public void close() throws IOException {
                        try {
                            super.close();
                        } finally {
                            lease.close();
                        }
                    }
                };
            } catch (IOException | RuntimeException failure) {
                lease.close();
                throw failure;
            }
        }

        @Override
        public void writeStream(StorageConnection config, String relativePath, InputStream dataStream, long contentLength,
                                String storageClass) throws IOException {
            WriteOptions options = writeOptions(storageClass);
            call(config, connector -> { connector.write(relativePath, dataStream, contentLength, options); return null; });
        }

        @Override
        public void replaceWithSymlink(StorageConnection config, String relativePath, String targetReference,
                                       RestoreCommit commit) throws IOException {
            call(config, connector -> { connector.writeStub(relativePath, targetReference, commit::run); return null; });
        }

        @Override
        public void restore(StorageConnection config, String relativePath, InputStream stream, long contentLength,
                            RestoreCommit commit) throws IOException {
            call(config, connector -> { connector.restore(relativePath, stream, contentLength, commit::run); return null; });
        }

        @Override
        public void deleteFile(StorageConnection config, String relativePath) throws IOException {
            call(config, connector -> { connector.delete(relativePath); return null; });
        }

        @Override
        public boolean deleteEmptyDirectory(StorageConnection config, String relativePath) throws IOException {
            return call(config, connector -> connector.deleteEmptyDirectory(relativePath));
        }
    }
}
