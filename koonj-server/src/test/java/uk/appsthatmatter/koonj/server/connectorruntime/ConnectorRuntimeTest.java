package uk.appsthatmatter.koonj.server.connectorruntime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.koonj.server.entity.ConnectorBundleData;
import uk.appsthatmatter.koonj.server.entity.ConnectorInstallation;
import uk.appsthatmatter.koonj.server.entity.ProviderType;
import uk.appsthatmatter.koonj.server.entity.StorageAuthMode;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.koonj.server.repository.ConnectorBundleDataRepository;
import uk.appsthatmatter.storage.connector.bundle.BundleException;
import uk.appsthatmatter.storage.connector.bundle.catalog.Catalog;
import uk.appsthatmatter.storage.connector.bundle.signing.Hashes;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnectorRuntimeTest {
    @TempDir Path cache;
    private final Map<UUID, byte[]> stored = new ConcurrentHashMap<>();

    /** A bundle table that only answers {@code findById}. */
    private ConnectorBundleDataRepository data() {
        return (ConnectorBundleDataRepository) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ConnectorBundleDataRepository.class}, (proxy, method, arguments) -> {
                    if (!method.getName().equals("findById")) throw new UnsupportedOperationException(method.getName());
                    UUID id = (UUID) arguments[0];
                    byte[] bytes = stored.get(id);
                    return bytes == null ? Optional.empty() : Optional.of(new ConnectorBundleData(id, bytes));
                });
    }

    private ConnectorRuntimeSettings settings(boolean allowUnsigned) {
        return new ConnectorRuntimeSettings("", "", allowUnsigned, true, cache.toString(), "", false, false);
    }

    private static ConnectorInstallation installation(String id, String version, String sha, ConnectorInstallation.Source source) {
        var installation = new ConnectorInstallation();
        installation.setId(UUID.randomUUID());
        installation.setConnectorId(id);
        installation.setVersion(version);
        installation.setSha256(sha);
        installation.setSource(source);
        return installation;
    }

    @Test
    void bootstrapS3LoadsInItsOwnClassLoaderWithoutTheSdkOnTheServerClasspath() throws Exception {
        var data = data();
        var bundles = new ConnectorBundles(settings(false), data);
        byte[] shipped = bundles.bootstrapBundle("s3").orElseThrow();
        var verified = bundles.verifyBootstrap(shipped);
        assertThat(verified.manifest().id()).isEqualTo("s3");
        // Bootstrap bundles are unsigned, so they are not accepted as uploads without trusted keys.
        assertThatThrownBy(() -> bundles.verify(shipped)).isInstanceOf(BundleException.class);

        var installed = installation("s3", verified.manifest().version(), Hashes.sha256(shipped),
                ConnectorInstallation.Source.BOOTSTRAP);
        stored.put(installed.getId(), shipped);
        try (var loaded = bundles.load(installed)) {
            assertThat(loaded.provider().descriptor().id()).isEqualTo("s3");
            assertThat(loaded.provider().descriptor().credentialKinds()).extracting("id").containsExactly("access-keys");
            assertThat(loaded.classLoader()).isNotSameAs(ConnectorRuntimeTest.class.getClassLoader());
            assertThat(loaded.classLoader().loadClass("software.amazon.awssdk.services.s3.S3Client")).isNotNull();
            assertThatThrownBy(() -> Class.forName("software.amazon.awssdk.services.s3.S3Client"))
                    .isInstanceOf(ClassNotFoundException.class);
        }
        // A second load is served from the disk cache, without the database.
        stored.remove(installed.getId());
        try (var loaded = bundles.load(installed)) {
            assertThat(loaded.provider().descriptor().id()).isEqualTo("s3");
        }
    }

    @Test
    void tamperedOrReplacedBundlesAreRefused() throws Exception {
        var data = data();
        var bundles = new ConnectorBundles(settings(false), data);
        byte[] shipped = bundles.bootstrapBundle("smb").orElseThrow();
        String version = bundles.verifyBootstrap(shipped).manifest().version();

        byte[] tampered = shipped.clone();
        tampered[tampered.length / 2] ^= 1;
        var recorded = installation("smb", version, Hashes.sha256(shipped), ConnectorInstallation.Source.BOOTSTRAP);
        stored.put(recorded.getId(), tampered);
        assertThatThrownBy(() -> bundles.load(recorded)).isInstanceOf(BundleException.class).hasMessageContaining("SHA-256");

        // A bootstrap record must match the bundle this server ships, even if its own bytes are consistent.
        var foreign = installation("smb", version, Hashes.sha256(tampered), ConnectorInstallation.Source.BOOTSTRAP);
        stored.put(foreign.getId(), tampered);
        assertThatThrownBy(() -> bundles.load(foreign)).isInstanceOf(BundleException.class).hasMessageContaining("Reinstall");

        // Uploaded bundles are verified against the trusted keys again on every load.
        var uploaded = installation("smb", version, Hashes.sha256(shipped), ConnectorInstallation.Source.UPLOAD);
        stored.put(uploaded.getId(), shipped);
        assertThatThrownBy(() -> new ConnectorBundles(settings(false), data).load(uploaded)).isInstanceOf(BundleException.class);
        try (var loaded = new ConnectorBundles(settings(true), data).load(uploaded)) {
            assertThat(loaded.provider().descriptor().id()).isEqualTo("smb");
        }
    }

    @Test
    void legacyConnectionsMapToConnectorsPresetsAndOptions() {
        var s3 = new StorageConnection();
        s3.setProviderType(ProviderType.RUSTFS);
        s3.setRegion("eu-west-2");
        s3.setObjectPrefix("data/archive");
        s3.setPathStyleAccessEnabled(false);
        s3.setAuthMode(StorageAuthMode.ENCRYPTED_CREDENTIALS);
        ConnectorMigration.migrate(s3);
        assertThat(s3.getConnectorId()).isEqualTo("s3");
        assertThat(s3.getPreset()).isEqualTo("rustfs");
        assertThat(s3.getOptions()).containsEntry("region", "eu-west-2").containsEntry("prefix", "data/archive")
                .containsEntry("pathStyle", false);
        assertThat(s3.getCredentialKind()).isEqualTo("access-keys");

        var nas = new StorageConnection();
        nas.setProviderType(ProviderType.NAS);
        nas.setAuthMode(StorageAuthMode.HOST_IDENTITY);
        ConnectorMigration.migrate(nas);
        assertThat(nas.getConnectorId()).isEqualTo("local");
        assertThat(nas.getPreset()).isEqualTo("nas");
        assertThat(nas.getOptions()).isEmpty();
        assertThat(nas.getCredentialKind()).isNull();
        assertThat(LegacyProviders.type("s3", "aws")).contains(ProviderType.AWS_S3);
        assertThat(LegacyProviders.type("gcs", "default")).isEmpty();
    }

    @Test
    void newerBundlesUpgradeBuiltInConnectorsWhichRemainTheFallback() throws Exception {
        var bundled = installation("local", "0.2.0", "a", ConnectorInstallation.Source.CATALOG);
        var older = installation("local", "0.0.9", "b", ConnectorInstallation.Source.UPLOAD);
        // Nothing installed, or nothing newer: the built-in version serves.
        assertThat(ConnectorRegistry.select("local", "0.1.0", List.of(), null)).isNull();
        assertThat(ConnectorRegistry.select("local", "0.1.0", List.of(older), null)).isNull();
        // A newer bundle takes over, unless the project pins the built-in version.
        assertThat(ConnectorRegistry.select("local", "0.1.0", List.of(older, bundled), null)).isSameAs(bundled);
        assertThat(ConnectorRegistry.select("local", "0.1.0", List.of(bundled), "0.1.0")).isNull();
        assertThat(ConnectorRegistry.select("local", "0.1.0", List.of(older, bundled), "0.0.9")).isSameAs(older);
        assertThatThrownBy(() -> ConnectorRegistry.select("local", "0.1.0", List.of(bundled), "0.3.0"))
                .hasMessageContaining("local 0.3.0 is not installed");
        // Connectors that are not built in need an installed version.
        assertThat(ConnectorRegistry.select("gcs", null, List.of(older, bundled), null)).isSameAs(bundled);
        assertThatThrownBy(() -> ConnectorRegistry.select("gcs", null, List.of(), null))
                .hasMessageContaining("gcs is not installed");
    }

    @Test
    void versionsOrderNumericallyWithReleasesAfterPreReleases() {
        assertThat(ConnectorVersions.compare("1.10.0", "1.9.3")).isPositive();
        assertThat(ConnectorVersions.compare("2.0.0", "2.0.0-rc.1")).isPositive();
        assertThat(ConnectorVersions.compare("1.0.0+build.5", "1.0.0")).isZero();
        assertThat(ConnectorVersions.compare("1.0.0-rc.10", "1.0.0-rc.9")).isPositive();
        assertThat(ConnectorVersions.compare("1.0.0-alpha", "1.0.0-alpha.1")).isNegative();
        assertThat(ConnectorVersions.compare("1.0.0-1", "1.0.0-alpha")).isNegative();
    }

    @Test
    void hostAllowlistMatchesExactHostsAndSubdomains() {
        var open = settings(false);
        assertThat(open.allowsHost("anything.example")).isTrue();
        var restricted = new ConnectorRuntimeSettings("", "", false, true, cache.toString(),
                "storage.example.test, *.blob.core.windows.net", false, false);
        assertThat(restricted.allowsHost("storage.example.test")).isTrue();
        assertThat(restricted.allowsHost("account.blob.core.windows.net")).isTrue();
        assertThat(restricted.allowsHost("blob.core.windows.net.evil.test")).isFalse();
        assertThat(restricted.allowsHost("other.example.test")).isFalse();
        assertThatThrownBy(() -> new ConnectorRuntimeSettings("http://catalog.example.test/index.json", "", false, true,
                cache.toString(), "", false, false)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void catalogDownloadsResolveToHttpsLocationsOnly() throws Exception {
        var settings = new ConnectorRuntimeSettings("https://owner.github.io/storage-connectors/catalog.json", "",
                false, true, cache.toString(), "", false, false);
        var client = new ConnectorCatalogClient(settings);
        java.util.function.Function<String, Catalog.Entry> entry = url -> new Catalog.Entry("s3", "1.0.0", "1.1",
                "S3", url, "a".repeat(64), 10, null, null);
        assertThat(client.downloadUrl(entry.apply(
                "https://github.com/owner/storage-connectors/releases/download/v1.0.0/s3-1.0.0.connector.zip")))
                .isEqualTo("https://github.com/owner/storage-connectors/releases/download/v1.0.0/s3-1.0.0.connector.zip");
        assertThat(client.downloadUrl(entry.apply("bundles/s3-1.0.0.connector.zip")))
                .isEqualTo("https://owner.github.io/storage-connectors/bundles/s3-1.0.0.connector.zip");
        assertThat(client.downloadUrl(entry.apply("//user:secret@evil.example/s3.zip"))).isNull();
        assertThatThrownBy(() -> client.download(entry.apply("//user:secret@evil.example/s3.zip")))
                .isInstanceOf(BundleException.class).hasMessageContaining("HTTPS");
        // The catalog itself refuses absolute locations that are not HTTPS.
        assertThatThrownBy(() -> entry.apply("file:/etc/passwd")).hasMessageContaining("HTTPS");
    }
}
