package uk.appsthatmatter.koonj.server.service;

import uk.appsthatmatter.koonj.server.connector.StoragePaths;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.ConfigField;
import uk.appsthatmatter.storage.connector.api.config.ConfigSchema;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorCapabilities;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.descriptor.CredentialKind;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;
import uk.appsthatmatter.storage.connector.api.storage.EntryType;
import uk.appsthatmatter.storage.connector.api.storage.ScannedFileInfo;
import uk.appsthatmatter.storage.connector.api.storage.StorageLocation;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.WriteOptions;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.awaitility.Awaitility.await;

/**
 * An in-memory object store registered as the {@code s3} connector, with the real S3 connector's presets, options
 * and credential kind. Every connection shares one set of objects. It also accepts host identity, which the real
 * connector does not, so fixtures can register buckets without credentials.
 */
class TestBucket implements ConnectorProvider {
    record ObjectData(byte[] bytes, Instant modified) {}

    private static final ConnectorDescriptor DESCRIPTOR = new ConnectorDescriptor("s3", "1.0.0", ConnectorApi.VERSION,
            "S3 object storage (test)", "cloud",
            List.of(new Preset("aws", "Amazon S3", "cloud", Map.of("pathStyle", false)),
                    Preset.of("minio", "MinIO", "server"), Preset.of("rustfs", "RustFS", "server"),
                    Preset.of("scality", "Scality", "server"), Preset.of("custom", "Other S3-compatible", "cloud-cog")),
            new ConnectorCapabilities(StorageKind.OBJECT, false, true, StubStrategy.NONE, true, false, false),
            ConfigSchema.of(ConfigField.string("region", "Region").withDefault("us-east-1"),
                    ConfigField.string("prefix", "Object prefix").withMaxLength(1024),
                    ConfigField.bool("pathStyle", "Path-style access").withDefault(true)),
            List.of(new CredentialKind("access-keys", "Access keys", ConfigSchema.of(
                    ConfigField.string("accessKeyId", "Access key ID").asRequired(),
                    ConfigField.string("secretAccessKey", "Secret access key").asRequired().asSecret(),
                    ConfigField.string("sessionToken", "Session token").asSecret()))),
            List.of("aws-default-chain", "host"));

    final Map<String, ObjectData> objects = new ConcurrentHashMap<>();
    private volatile ReadGate gate;
    volatile String corruptReads;
    volatile String failDelete;
    volatile Instant coldReady;

    void reset() {
        objects.clear();
        gate = null;
        corruptReads = null;
        failDelete = null;
        coldReady = null;
    }

    ReadGate blockRead(String pathPrefix) {
        return blockRead(pathPrefix, 1);
    }

    ReadGate blockRead(String pathPrefix, int readers) {
        return blockRead(pathPrefix, readers, Duration.ofSeconds(10));
    }

    ReadGate blockRead(String pathPrefix, int readers, Duration timeout) {
        gate = new ReadGate(pathPrefix, new CountDownLatch(readers), new CountDownLatch(1), timeout);
        return gate;
    }

    void coldReady(Instant ready) { coldReady = ready; }

    void put(String path, byte[] bytes) { objects.put(path, new ObjectData(bytes, Instant.now())); }

    /** Deletes an object behind Koonj's back, as another client of the bucket would. */
    void deleteFile(StorageConnection ignored, String path) throws IOException {
        if (path.equals(failDelete)) throw new IOException("Delete failed");
        objects.remove(path);
    }

    @Override public ConnectorDescriptor descriptor() { return DESCRIPTOR; }

    @Override
    public Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context) {
        return new Bucket(config, credentials);
    }

    private class Bucket implements Connector {
        private final ConnectionConfig config;
        private final CredentialMaterial credentials;

        Bucket(ConnectionConfig config, CredentialMaterial credentials) {
            this.config = config;
            this.credentials = credentials;
        }

        @Override public StorageLocation location() {
            return new StorageLocation("test-bucket:" + config.location(), "", false);
        }
        @Override public void checkConnectivity() {}
        @Override public void testAccess() throws IOException {
            if (credentials instanceof CredentialMaterial.Secrets secrets
                    && "invalid-fixture".equals(secrets.source().current().get("accessKeyId"))) {
                throw new StorageException(StorageException.Reason.CREDENTIALS, "The storage probe rejected the credential");
            }
        }

        @Override
        public void visitFiles(String path, Consumer<ScannedFileInfo> visitor) {
            objects.entrySet().stream()
                    .filter(item -> !StoragePaths.isArchiveStagingKey(item.getKey()))
                    .filter(item -> path.isEmpty() || item.getKey().equals(path) || item.getKey().startsWith(path + "/"))
                    .map(item -> info(item.getKey(), item.getValue()))
                    .forEach(visitor);
        }

        @Override
        public Optional<ScannedFileInfo> stat(String path) {
            ObjectData data = objects.get(path);
            return data == null ? Optional.empty() : Optional.of(info(path, data));
        }

        @Override
        public InputStream openRead(String path, long size) throws IOException {
            ReadGate current = gate;
            if (current != null && path.startsWith(current.pathPrefix())) {
                current.entered().countDown();
                try {
                    if (!current.release().await(current.timeout().toMillis(), TimeUnit.MILLISECONDS)) {
                        throw new IOException("Read gate timed out");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
            }
            ObjectData data = objects.get(path);
            if (data == null) throw new StorageException(StorageException.Reason.NOT_FOUND, "Object not found: " + path);
            byte[] bytes = data.bytes().clone();
            if (path.equals(corruptReads)) bytes[0] ^= 1;
            return new ByteArrayInputStream(bytes);
        }

        @Override
        public void write(String path, InputStream data, long length, WriteOptions options) throws IOException {
            byte[] bytes = data.readAllBytes();
            if (bytes.length != length) throw new IOException("Unexpected length");
            put(path, bytes);
        }

        @Override public void delete(String path) throws IOException { deleteFile(null, path); }

        @Override public Optional<Instant> requestColdRestore(String path) { return Optional.ofNullable(coldReady); }
    }

    private static ScannedFileInfo info(String key, ObjectData data) {
        return new ScannedFileInfo(key, data.bytes().length, data.modified(), "STANDARD", StorageTier.HOT, EntryType.FILE, null);
    }
}

record ReadGate(String pathPrefix, CountDownLatch entered, CountDownLatch release, Duration timeout) {
    void awaitRead() {
        await().atMost(timeout).until(() -> entered.getCount() == 0);
    }
}
