package uk.appsthatmatter.koonj.server.connectorruntime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uk.appsthatmatter.koonj.server.entity.ConnectorInstallation;
import uk.appsthatmatter.koonj.server.repository.ConnectorBundleDataRepository;
import uk.appsthatmatter.storage.connector.bundle.BundleException;
import uk.appsthatmatter.storage.connector.bundle.BundleVerifier;
import uk.appsthatmatter.storage.connector.bundle.VerifiedBundle;
import uk.appsthatmatter.storage.connector.bundle.loader.LoadedConnector;
import uk.appsthatmatter.storage.connector.bundle.signing.Hashes;
import uk.appsthatmatter.storage.connector.bundle.signing.TrustedKeys;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Verifies, caches and loads connector bundles. The database holds every installed bundle; each node keeps a copy
 * in {@code KOONJ_CONNECTOR_CACHE_DIR} and checks its SHA-256 (and signature) again whenever it loads one.
 *
 * <p>Bootstrap bundles ship inside Koonj and migrate existing deployments. They may be unsigned in development
 * builds, so instead of a signature they must match, byte for byte, the bundle on this server's classpath.
 */
@Component
public class ConnectorBundles {
    private static final Logger LOG = LoggerFactory.getLogger(ConnectorBundles.class);
    static final String BOOTSTRAP_DIRECTORY = "connectors/bootstrap/";

    private final ConnectorRuntimeSettings settings;
    private final ConnectorBundleDataRepository bundles;
    private final Map<String, Optional<byte[]>> bootstrap = new ConcurrentHashMap<>();

    public ConnectorBundles(ConnectorRuntimeSettings settings, ConnectorBundleDataRepository bundles) {
        this.settings = settings;
        this.bundles = bundles;
    }

    /** Checks an uploaded or downloaded bundle against the trusted keys. */
    public VerifiedBundle verify(byte[] bytes) throws BundleException {
        return new BundleVerifier(settings.trustedKeys(), settings.allowUnsigned()).verify(bytes);
    }

    /** The bootstrap bundle shipped for {@code connectorId}, if any. */
    public Optional<byte[]> bootstrapBundle(String connectorId) {
        return bootstrap.computeIfAbsent(connectorId, id -> {
            if (!id.matches("[a-z0-9][a-z0-9-]*")) return Optional.empty();
            try (InputStream in = ConnectorBundles.class.getClassLoader()
                    .getResourceAsStream(BOOTSTRAP_DIRECTORY + id + ".connector.zip")) {
                return in == null ? Optional.empty() : Optional.of(in.readAllBytes());
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }

    /** Verifies a bootstrap bundle; it needs no signature because it ships with this server. */
    public VerifiedBundle verifyBootstrap(byte[] bytes) throws BundleException {
        return new BundleVerifier(TrustedKeys.NONE, true).verify(bytes);
    }

    /** Fetches, checks and loads an installed bundle in its own class loader. */
    LoadedConnector load(ConnectorInstallation installation) throws IOException {
        byte[] bytes = cached(installation).orElse(null);
        if (bytes == null) {
            bytes = bundles.findById(installation.getId()).map(data -> data.getBytes())
                    .orElseThrow(() -> new BundleException("The bundle of connector " + installation.getConnectorId()
                            + " " + installation.getVersion() + " is missing"));
            requireHash(installation, bytes);
            cache(installation, bytes);
        }
        BundleVerifier verifier;
        if (installation.getSource() == ConnectorInstallation.Source.BOOTSTRAP) {
            byte[] shipped = bootstrapBundle(installation.getConnectorId()).orElse(null);
            if (shipped == null || !Hashes.sha256(shipped).equals(installation.getSha256())) {
                throw new BundleException("Bootstrap connector " + installation.getConnectorId()
                        + " no longer matches the bundle shipped with this server. Reinstall it");
            }
            verifier = new BundleVerifier(TrustedKeys.NONE, true);
        } else {
            verifier = new BundleVerifier(settings.trustedKeys(), settings.allowUnsigned());
        }
        Path directory = settings.cacheDirectory().resolve("loaded")
                .resolve(installation.getConnectorId() + "-" + installation.getVersion() + "-" + UUID.randomUUID());
        Files.createDirectories(directory.getParent());
        VerifiedBundle verified = verifier.verifyAndExtract(bytes, directory);
        if (!verified.manifest().id().equals(installation.getConnectorId())
                || !verified.manifest().version().equals(installation.getVersion())) {
            delete(directory);
            throw new BundleException("The cached bundle does not match its installation");
        }
        LOG.info("Connector loaded id={} version={} sha256={} signer={}", installation.getConnectorId(),
                installation.getVersion(), installation.getSha256(), verified.signerKeyId());
        return LoadedConnector.load(verified);
    }

    private static void requireHash(ConnectorInstallation installation, byte[] bytes) throws BundleException {
        if (!Hashes.sha256(bytes).equals(installation.getSha256())) {
            throw new BundleException("The stored bundle of connector " + installation.getConnectorId()
                    + " does not match its SHA-256");
        }
    }

    private Path cacheFile(ConnectorInstallation installation) {
        return settings.cacheDirectory().resolve("bundles").resolve(installation.getSha256() + ".connector.zip");
    }

    private Optional<byte[]> cached(ConnectorInstallation installation) {
        Path file = cacheFile(installation);
        try {
            if (!Files.isRegularFile(file)) return Optional.empty();
            byte[] bytes = Files.readAllBytes(file);
            if (Hashes.sha256(bytes).equals(installation.getSha256())) return Optional.of(bytes);
            LOG.warn("Discarding a cached connector bundle with the wrong SHA-256 id={}", installation.getConnectorId());
            Files.deleteIfExists(file);
        } catch (IOException failure) {
            LOG.warn("Could not read the connector bundle cache id={} reason={}", installation.getConnectorId(),
                    failure.getMessage());
        }
        return Optional.empty();
    }

    private void cache(ConnectorInstallation installation, byte[] bytes) {
        Path file = cacheFile(installation);
        try {
            Files.createDirectories(file.getParent());
            Path partial = Files.createTempFile(file.getParent(), ".partial-", ".zip");
            Files.write(partial, bytes);
            Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            // The cache only saves database reads; the bundle still loads.
            LOG.warn("Could not cache the connector bundle id={} reason={}", installation.getConnectorId(),
                    failure.getMessage());
        }
    }

    static void delete(Path directory) {
        if (directory == null || !Files.exists(directory)) return;
        try {
            Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException failure) {
            LOG.warn("Could not remove an unloaded connector directory {} reason={}", directory, failure.getMessage());
        }
    }
}
