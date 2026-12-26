package uk.appsthatmatter.koonj.server.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import uk.appsthatmatter.koonj.server.connector.FileAttributes;
import uk.appsthatmatter.koonj.server.connector.ScannedFileInfo;
import uk.appsthatmatter.koonj.server.connector.StorageCapacity;
import uk.appsthatmatter.koonj.server.connector.StorageConnector;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/** Keeps every byte that a bulk transfer reads from or writes to a connection within the connection's bandwidth. */
record ThrottledConnector(StorageConnector delegate, TransferThrottle throttle) implements StorageConnector {
    private static final Logger LOG = LoggerFactory.getLogger(ThrottledConnector.class);

    private final class Metered extends FilterInputStream {
        private final StorageConnection connection;
        private long unpaid;

        Metered(StorageConnection connection, InputStream stream) {
            super(stream);
            this.connection = connection;
        }

        private void moved(long count) throws IOException {
            if (count <= 0) return;
            unpaid += count;
            if (unpaid >= TransferThrottle.MIN_CHARGE) unpaid = throttle.charge(connection.getId(), unpaid, false);
        }

        /** The bytes have already moved, so a problem here must not turn a finished transfer into a failed one. */
        void settle() {
            try {
                unpaid = throttle.charge(connection.getId(), unpaid, true);
            } catch (IOException | RuntimeException failure) {
                LOG.warn("Could not count the last bytes of a transfer on connection {}", connection.getId(), failure);
            }
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value >= 0) moved(1);
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = super.read(bytes, offset, length);
            moved(count);
            return count;
        }

        @Override
        public long skip(long length) throws IOException {
            long count = super.skip(length);
            moved(count);
            return count;
        }

        @Override
        public void close() throws IOException {
            super.close();
            settle();
        }
    }

    @FunctionalInterface
    private interface Write { void run(InputStream stream) throws IOException; }

    /** The caller closes the stream that it passed in. */
    private void write(StorageConnection config, InputStream stream, Write write) throws IOException {
        var metered = new Metered(config, stream);
        write.run(metered);
        metered.settle();
    }

    @Override
    public InputStream openReadStream(StorageConnection config, String path) throws IOException {
        return new Metered(config, delegate.openReadStream(config, path));
    }

    @Override
    public InputStream openTransferStream(StorageConnection config, String path, long size) throws IOException {
        return new Metered(config, delegate.openTransferStream(config, path, size));
    }

    @Override
    public void writeStream(StorageConnection config, String path, InputStream data, long length, String storageClass) throws IOException {
        write(config, data, stream -> delegate.writeStream(config, path, stream, length, storageClass));
    }

    @Override
    public void restore(StorageConnection config, String path, InputStream data, long length, RestoreCommit commit) throws IOException {
        write(config, data, stream -> delegate.restore(config, path, stream, length, commit));
    }

    @Override public ConnectorDescriptor descriptor() { return delegate.descriptor(); }
    @Override public StorageLocation location(StorageConnection config) throws IOException { return delegate.location(config); }
    @Override public void checkConnectivity(StorageConnection config) throws IOException { delegate.checkConnectivity(config); }
    @Override public Optional<StorageCapacity> capacity(StorageConnection config) throws IOException { return delegate.capacity(config); }
    @Override public void testConnection(StorageConnection config) throws IOException { delegate.testConnection(config); }

    @Override
    public void testConnection(StorageConnection config, CredentialMaterial credentials) throws IOException {
        delegate.testConnection(config, credentials);
    }

    @Override
    public Optional<Instant> requestColdRestore(StorageConnection config, String key) throws IOException {
        return delegate.requestColdRestore(config, key);
    }

    @Override
    public void visitFiles(StorageConnection config, String path, Consumer<ScannedFileInfo> visitor) throws IOException {
        delegate.visitFiles(config, path, visitor);
    }

    @Override
    public void visitFolderFiles(StorageConnection config, String folder, Consumer<ScannedFileInfo> visitor) throws IOException {
        delegate.visitFolderFiles(config, folder, visitor);
    }

    @Override
    public Optional<ScannedFileInfo> statFile(StorageConnection config, String path) throws IOException {
        return delegate.statFile(config, path);
    }

    @Override
    public FileAttributes fileAttributes(StorageConnection config, String path) throws IOException {
        return delegate.fileAttributes(config, path);
    }

    @Override
    public List<ProviderChecksum> providerChecksums(StorageConnection config, String path) throws IOException {
        return delegate.providerChecksums(config, path);
    }

    @Override
    public void replaceWithSymlink(StorageConnection config, String path, String target, RestoreCommit commit) throws IOException {
        delegate.replaceWithSymlink(config, path, target, commit);
    }

    @Override public void deleteFile(StorageConnection config, String path) throws IOException { delegate.deleteFile(config, path); }

    @Override
    public boolean deleteEmptyDirectory(StorageConnection config, String path) throws IOException {
        return delegate.deleteEmptyDirectory(config, path);
    }
}
