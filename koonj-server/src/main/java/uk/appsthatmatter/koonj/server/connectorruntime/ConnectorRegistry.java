package uk.appsthatmatter.koonj.server.connectorruntime;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uk.appsthatmatter.koonj.server.entity.ConnectorInstallation;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.koonj.server.entity.StorageRole;
import uk.appsthatmatter.koonj.server.repository.ConnectorInstallationRepository;
import uk.appsthatmatter.koonj.server.repository.ProjectConnectorRepository;
import uk.appsthatmatter.koonj.server.storageauth.StorageCredentialFactory;
import uk.appsthatmatter.storage.connector.api.Connector;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.ConnectorProvider;
import uk.appsthatmatter.storage.connector.api.Connectors;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.config.AccessRole;
import uk.appsthatmatter.storage.connector.api.config.ConnectionConfig;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.bundle.loader.LoadedConnector;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Maps connector ids to providers and storage connections to open connectors. Replaces the compiled-in connector
 * factory.
 *
 * <ul>
 *   <li>Built-in connectors ({@code local}) come from this server's classpath. Every other connector is an
 *       installed bundle, loaded lazily in its own class loader the first time a node needs it, so the server and
 *       the transfer worker need no broadcast.</li>
 *   <li>A project uses its pinned version, or the newest installed one. Resolutions are cached for
 *       {@value #RESOLUTION_SECONDS} seconds, so other nodes notice upgrades within that time.</li>
 *   <li>Open connectors are cached per connection and leased per call. When a connection, its credentials or its
 *       connector version change, the old instance is retired and closed once its last lease ends, so running jobs
 *       finish on the version they started with.</li>
 *   <li>Idle connectors and unused class loaders are released after {@value #IDLE_MINUTES} minutes.</li>
 * </ul>
 */
@Component
public class ConnectorRegistry {
    private static final Logger LOG = LoggerFactory.getLogger(ConnectorRegistry.class);
    static final int RESOLUTION_SECONDS = 30;
    static final int IDLE_MINUTES = 10;

    private final ConnectorInstallationRepository installations;
    private final ProjectConnectorRepository projects;
    private final ConnectorBundles bundles;
    private final StorageCredentialFactory credentials;
    private final ConnectorRuntimeSettings settings;
    private final Environment environment;
    private final MeterRegistry meters;
    private final Clock clock;
    private final Map<String, ConnectorProvider> builtIn;
    private final Map<UUID, Loaded> loaded = new ConcurrentHashMap<>();
    private final Map<String, CachedResolution> resolutions = new ConcurrentHashMap<>();
    private final Map<UUID, OpenConnector> open = new ConcurrentHashMap<>();
    private final Map<UUID, Object> locks = new ConcurrentHashMap<>();

    public ConnectorRegistry(ConnectorInstallationRepository installations, ProjectConnectorRepository projects,
                             ConnectorBundles bundles, StorageCredentialFactory credentials,
                             ConnectorRuntimeSettings settings, Environment environment,
                             ObjectProvider<MeterRegistry> meters, ObjectProvider<ConnectorProvider> extraProviders) {
        this.installations = installations;
        this.projects = projects;
        this.bundles = bundles;
        this.credentials = credentials;
        this.settings = settings;
        this.environment = environment;
        this.meters = meters.getIfAvailable();
        this.clock = Clock.systemUTC();
        var providers = new LinkedHashMap<>(Connectors.discover(ConnectorRegistry.class.getClassLoader()));
        // Providers declared as beans, such as test doubles, take precedence over the classpath.
        extraProviders.orderedStream().forEach(provider -> providers.put(provider.descriptor().id(), provider));
        providers.values().forEach(provider -> {
            if (!ConnectorApi.supports(provider.descriptor().apiVersion())) {
                throw new IllegalStateException("Built-in connector " + provider.descriptor().id() + " needs API "
                        + provider.descriptor().apiVersion());
            }
        });
        this.builtIn = Map.copyOf(providers);
        LOG.info("Built-in connectors: {}", builtIn.keySet());
    }

    /** A connector version chosen for a project. {@code installationId} is {@code null} for built-in connectors. */
    public record Resolved(String connectorId, String version, ConnectorProvider provider, UUID installationId) {
        public ConnectorDescriptor descriptor() { return provider.descriptor(); }
    }

    /** An open connector, held for the duration of one call or one transfer. */
    public final class Lease implements AutoCloseable {
        private final OpenConnector instance;
        private boolean closed;

        private Lease(OpenConnector instance) { this.instance = instance; }

        public Connector connector() { return instance.connector; }

        public ConnectorDescriptor descriptor() { return instance.resolved.descriptor(); }

        @Override
        public synchronized void close() {
            if (closed) return;
            closed = true;
            instance.release();
        }
    }

    public boolean isBuiltIn(String connectorId) { return builtIn.containsKey(connectorId); }

    public Map<String, ConnectorProvider> builtIn() { return builtIn; }

    /**
     * The version {@code project} uses: its pinned version, otherwise the newest one. A built-in connector, such as
     * {@code local}, is upgraded by installing a newer bundle of it; the built-in version serves until then, and again
     * once every newer bundle is removed.
     */
    public Resolved resolve(String connectorId, UUID project) throws StorageException {
        Objects.requireNonNull(connectorId, "connectorId");
        String key = connectorId + "\u0000" + project;
        CachedResolution cached = resolutions.get(key);
        Instant now = clock.instant();
        UUID installationId = cached != null && now.isBefore(cached.expiresAt()) ? cached.installationId() : null;
        if (installationId == null) {
            ConnectorInstallation chosen = choose(connectorId, project);
            installationId = chosen == null ? BUILT_IN : chosen.getId();
            resolutions.put(key, new CachedResolution(installationId, now.plusSeconds(RESOLUTION_SECONDS)));
        }
        if (BUILT_IN.equals(installationId)) {
            ConnectorProvider shipped = builtIn.get(connectorId);
            return new Resolved(connectorId, shipped.descriptor().version(), shipped, null);
        }
        return loaded(installationId);
    }

    /** The installation {@code project} uses, or {@code null} for the built-in version. */
    private ConnectorInstallation choose(String connectorId, UUID project) throws StorageException {
        var candidates = installations.findByConnectorIdAndStatus(connectorId, ConnectorInstallation.Status.INSTALLED);
        String pinned = project == null ? null : projects.findByProjectIdAndConnectorId(project, connectorId)
                .map(setting -> setting.getPinnedVersion()).orElse(null);
        ConnectorProvider shipped = builtIn.get(connectorId);
        return select(connectorId, shipped == null ? null : shipped.descriptor().version(), candidates, pinned);
    }

    /**
     * Chooses among installed versions and, for a built-in connector, its built-in version ({@code null} when it
     * is not built in). Returns {@code null} when the built-in version is chosen: when it is pinned, or when no
     * installed version is newer. Otherwise the pinned version, or the newest.
     */
    static ConnectorInstallation select(String connectorId, String builtInVersion, List<ConnectorInstallation> candidates,
                                        String pinned) throws StorageException {
        if (pinned != null) {
            if (pinned.equals(builtInVersion)) return null;
            return candidates.stream().filter(candidate -> candidate.getVersion().equals(pinned)).findFirst()
                    .orElseThrow(() -> new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                            "Connector " + connectorId + " " + pinned + " is not installed"));
        }
        Optional<ConnectorInstallation> newest = candidates.stream()
                .max(Comparator.comparing(ConnectorInstallation::getVersion, ConnectorVersions::compare));
        if (builtInVersion != null
                && (newest.isEmpty() || ConnectorVersions.compare(newest.get().getVersion(), builtInVersion) <= 0)) {
            return null;
        }
        return newest.orElseThrow(() -> new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                "Connector " + connectorId + " is not installed"));
    }

    private Resolved loaded(UUID installationId) throws StorageException {
        Loaded current = loaded.get(installationId);
        if (current == null) {
            synchronized (this) {
                current = loaded.get(installationId);
                if (current == null) {
                    ConnectorInstallation installation = installations.findById(installationId)
                            .filter(found -> found.getStatus() == ConnectorInstallation.Status.INSTALLED)
                            .orElseThrow(() -> new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                                    "The connector installation was removed"));
                    try {
                        LoadedConnector bundle = bundles.load(installation);
                        current = new Loaded(installation.getConnectorId(), installation.getVersion(), bundle);
                    } catch (IOException failure) {
                        LOG.error("Could not load connector id={} version={} reason={}", installation.getConnectorId(),
                                installation.getVersion(), failure.getMessage());
                        throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                                "Connector " + installation.getConnectorId() + " could not be loaded: " + failure.getMessage());
                    }
                    loaded.put(installationId, current);
                }
            }
        }
        current.lastUsed = clock.instant();
        return new Resolved(current.connectorId, current.version, current.bundle.provider(), installationId);
    }

    /** The descriptor of the connector version serving {@code connection}. */
    public ConnectorDescriptor descriptor(StorageConnection connection) throws StorageException {
        return resolve(connection.getConnectorId(), connection.getProjectId()).descriptor();
    }

    /** Leases the open connector of a saved connection, opening it with its stored credentials if needed. */
    public Lease lease(StorageConnection connection) throws IOException {
        if (connection.getId() == null) throw new IllegalArgumentException("Save the connection before using it");
        Resolved resolved = resolve(connection.getConnectorId(), connection.getProjectId());
        String fingerprint = fingerprint(connection, resolved);
        while (true) {
            OpenConnector current = open.get(connection.getId());
            if (current == null || !current.fingerprint.equals(fingerprint)) {
                synchronized (locks.computeIfAbsent(connection.getId(), ignored -> new Object())) {
                    current = open.get(connection.getId());
                    if (current == null || !current.fingerprint.equals(fingerprint)) {
                        OpenConnector replacement = openConnector(connection, resolved, fingerprint);
                        open.put(connection.getId(), replacement);
                        if (current != null) current.retire();
                        current = replacement;
                    }
                }
            }
            // A retired instance refuses new leases; the next pass sees its replacement.
            if (current.acquire()) return new Lease(current);
            open.remove(connection.getId(), current);
        }
    }

    /**
     * Opens {@code connection} with {@code material} instead of its stored credentials, for checking credentials
     * before they are saved. Not cached; close it after use.
     */
    public Connector openWith(StorageConnection connection, CredentialMaterial material) throws IOException {
        Resolved resolved = resolve(connection.getConnectorId(), connection.getProjectId());
        return open(resolved, config(connection), material);
    }

    private OpenConnector openConnector(StorageConnection connection, Resolved resolved, String fingerprint)
            throws IOException {
        var stored = credentials.create(connection);
        try {
            Connector connector = open(resolved, config(connection), stored.material());
            return new OpenConnector(connection.getId(), fingerprint, resolved, connector, stored);
        } catch (IOException | RuntimeException failure) {
            stored.close();
            throw failure;
        }
    }

    private Connector open(Resolved resolved, ConnectionConfig config, CredentialMaterial material) throws IOException {
        var context = new KoonjConnectorContext(resolved.connectorId(), environment, meters, settings);
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        // Some SDKs look up service implementations through the context class loader while they start.
        thread.setContextClassLoader(resolved.provider().getClass().getClassLoader());
        try {
            return Connectors.open(resolved.provider(), config, material, context);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    static ConnectionConfig config(StorageConnection connection) {
        AccessRole access = connection.getRole() == StorageRole.SOURCE ? AccessRole.READ : AccessRole.READ_WRITE;
        return new ConnectionConfig(connection.getId() == null ? null : connection.getId().toString(),
                connection.getPreset(), connection.getBasePathOrBucket(), connection.getEndpointUrl(),
                connection.getOptions(), access);
    }

    private static String fingerprint(StorageConnection connection, Resolved resolved) {
        var parts = new TreeMap<String, Object>();
        parts.put("connector", resolved.connectorId() + "@" + resolved.version() + "#" + resolved.installationId());
        parts.put("preset", connection.getPreset());
        parts.put("location", connection.getBasePathOrBucket());
        parts.put("endpoint", connection.getEndpointUrl());
        parts.put("options", connection.getOptions() == null ? null : new TreeMap<>(connection.getOptions()));
        parts.put("role", connection.getRole());
        parts.put("auth", connection.getAuthMode());
        parts.put("identity", connection.getIdentityMode());
        parts.put("secretRef", connection.getSecretRef());
        parts.put("roleArn", connection.getAwsRoleArn());
        parts.put("externalId", connection.getAwsExternalId());
        parts.put("kind", connection.getCredentialKind());
        parts.put("envelope", connection.getCredentialEnvelope() == null ? null
                : Arrays.hashCode(connection.getCredentialEnvelope()));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(parts.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Closes the open connector of a connection, after its current leases end. */
    public void evict(UUID connectionId) {
        OpenConnector current = open.remove(connectionId);
        if (current != null) current.retire();
    }

    /** Forgets cached version choices for a connector, after an install, upgrade, removal or pin change. */
    public void evictResolutions(String connectorId) {
        resolutions.keySet().removeIf(key -> key.startsWith(connectorId + "\u0000"));
    }

    /** Retires every open connector and class loader of an installation that was removed. */
    public void unload(UUID installationId) {
        open.values().stream().filter(item -> installationId.equals(item.resolved.installationId()))
                .forEach(item -> evict(item.connectionId));
        Loaded current = loaded.get(installationId);
        if (current != null) {
            current.removed = true;
            releaseUnused();
        }
    }

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    void sweep() {
        Instant idle = clock.instant().minus(Duration.ofMinutes(IDLE_MINUTES));
        open.values().stream().filter(item -> item.lastUsed.isBefore(idle)).forEach(item -> {
            if (open.remove(item.connectionId, item)) item.retire();
        });
        resolutions.values().removeIf(cached -> clock.instant().isAfter(cached.expiresAt()));
        releaseUnused();
    }

    private synchronized void releaseUnused() {
        Instant idle = clock.instant().minus(Duration.ofMinutes(IDLE_MINUTES));
        for (var entry : List.copyOf(loaded.entrySet())) {
            Loaded item = entry.getValue();
            boolean inUse = open.values().stream().anyMatch(instance -> entry.getKey().equals(instance.resolved.installationId()))
                    || item.users.get() > 0;
            if (inUse || !(item.removed || item.lastUsed.isBefore(idle))) continue;
            loaded.remove(entry.getKey());
            try {
                item.bundle.close();
            } catch (IOException failure) {
                LOG.warn("Could not close the class loader of connector {} {}", item.connectorId, item.version);
            }
            LOG.info("Connector unloaded id={} version={}", item.connectorId, item.version);
        }
    }

    /** Marks a cached resolution to the built-in version. */
    private static final UUID BUILT_IN = new UUID(0, 0);

    private record CachedResolution(UUID installationId, Instant expiresAt) {}

    private static final class Loaded {
        final String connectorId;
        final String version;
        final LoadedConnector bundle;
        volatile Instant lastUsed = Instant.now();
        volatile boolean removed;
        final java.util.concurrent.atomic.AtomicInteger users = new java.util.concurrent.atomic.AtomicInteger();

        Loaded(String connectorId, String version, LoadedConnector bundle) {
            this.connectorId = connectorId;
            this.version = version;
            this.bundle = bundle;
        }
    }

    private final class OpenConnector {
        final UUID connectionId;
        final String fingerprint;
        final Resolved resolved;
        final Connector connector;
        final StorageCredentialFactory.Credentials stored;
        private int leases;
        private boolean retired;
        private boolean closed;
        volatile Instant lastUsed;

        OpenConnector(UUID connectionId, String fingerprint, Resolved resolved, Connector connector,
                      StorageCredentialFactory.Credentials stored) {
            this.connectionId = connectionId;
            this.fingerprint = fingerprint;
            this.resolved = resolved;
            this.connector = connector;
            this.stored = stored;
            this.lastUsed = clock.instant();
            Loaded owner = resolved.installationId() == null ? null : loaded.get(resolved.installationId());
            if (owner != null) owner.users.incrementAndGet();
        }

        synchronized boolean acquire() {
            if (retired) return false;
            leases++;
            lastUsed = clock.instant();
            return true;
        }

        void release() {
            boolean close;
            synchronized (this) {
                leases--;
                lastUsed = clock.instant();
                close = retired && leases == 0;
            }
            if (close) closeNow();
        }

        void retire() {
            boolean close;
            synchronized (this) {
                retired = true;
                close = leases == 0;
            }
            if (close) closeNow();
        }

        private void closeNow() {
            synchronized (this) {
                if (closed) return;
                closed = true;
            }
            try {
                connector.close();
            } catch (IOException | RuntimeException failure) {
                LOG.warn("Closing connector {} failed: {}", resolved.connectorId(), failure.getMessage());
            } finally {
                stored.close();
                Loaded owner = resolved.installationId() == null ? null : loaded.get(resolved.installationId());
                if (owner != null) owner.users.decrementAndGet();
            }
        }
    }
}
