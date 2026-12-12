package uk.appsthatmatter.koonj.server.connectorruntime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import uk.appsthatmatter.koonj.server.entity.ConnectorBundleData;
import uk.appsthatmatter.koonj.server.entity.ConnectorInstallation;
import uk.appsthatmatter.koonj.server.repository.ConnectorBundleDataRepository;
import uk.appsthatmatter.koonj.server.repository.ConnectorInstallationRepository;
import uk.appsthatmatter.koonj.server.repository.ProjectConnectorRepository;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;
import uk.appsthatmatter.koonj.server.security.ApiKeyService;
import uk.appsthatmatter.koonj.server.security.JobActor;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.bundle.BundleException;
import uk.appsthatmatter.storage.connector.bundle.VerifiedBundle;
import uk.appsthatmatter.storage.connector.bundle.catalog.Catalog;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Installs, upgrades and removes connectors for the whole instance, and lists them with the catalog. Every change
 * is written to the {@code koonj.audit} log. None of it is offered to API keys, MCP or machine clients: installing
 * a connector runs its code inside the server.
 */
@Service
public class ConnectorAdministration {
    private static final Logger LOG = LoggerFactory.getLogger(ConnectorAdministration.class);
    private static final Logger AUDIT = LoggerFactory.getLogger("koonj.audit");

    private final ConnectorInstallationRepository installations;
    private final ConnectorBundleDataRepository bundleData;
    private final ProjectConnectorRepository projectSettings;
    private final StorageConnectionRepository connections;
    private final ConnectorBundles bundles;
    private final ConnectorCatalogClient catalog;
    private final ConnectorRegistry registry;
    private final ConnectorRuntimeSettings settings;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;
    private final String agentClientId;

    public ConnectorAdministration(ConnectorInstallationRepository installations, ConnectorBundleDataRepository bundleData,
                                   ProjectConnectorRepository projectSettings, StorageConnectionRepository connections,
                                   ConnectorBundles bundles, ConnectorCatalogClient catalog, ConnectorRegistry registry,
                                   ConnectorRuntimeSettings settings, TransactionTemplate transaction, ObjectMapper json,
                                   @org.springframework.beans.factory.annotation.Value("${KOONJ_AGENT_CLIENT_ID:koonj-agent}") String agentClientId) {
        this.installations = installations;
        this.bundleData = bundleData;
        this.projectSettings = projectSettings;
        this.connections = connections;
        this.bundles = bundles;
        this.catalog = catalog;
        this.registry = registry;
        this.settings = settings;
        this.transaction = transaction;
        this.json = json;
        this.agentClientId = agentClientId;
    }

    /** An installed connector version, or a built-in connector. */
    public record Installed(String id, String version, String apiVersion, String displayName, String source,
                            String sha256, long sizeBytes, String signerKeyId, String installedBy, Instant installedAt,
                            boolean builtIn, boolean inUse, JsonNode descriptor) {}

    /**
     * A catalog bundle. {@code downloadUrl} is its absolute HTTPS location, such as a GitHub release asset, for
     * browsers to download directly; it is {@code null} when the catalog gives no HTTPS location.
     */
    public record Available(String id, String version, String apiVersion, String displayName, String sha256,
                            long sizeBytes, String signerKeyId, boolean compatible, boolean installed,
                            String downloadUrl, JsonNode descriptor) {}

    /** The signed catalog as every project user may see it. */
    public record CatalogView(boolean configured, String error, Instant generatedAt, List<Available> entries) {}

    public record Overview(List<Installed> installed, List<Available> catalog, String catalogError,
                           boolean catalogConfigured, boolean uploadAllowed, boolean unsignedAllowed) {}

    public Overview overview() {
        var used = connections.connectorIdsInUse();
        var installed = new ArrayList<Installed>();
        registry.builtIn().values().forEach(provider -> {
            var descriptor = provider.descriptor();
            installed.add(new Installed(descriptor.id(), descriptor.version(), descriptor.apiVersion(),
                    descriptor.displayName(), "BUILT_IN", null, 0, null, null, null, true,
                    used.contains(descriptor.id()), tree(descriptor.toJson())));
        });
        for (var item : installations.findByStatusOrderByConnectorIdAscInstalledAtDesc(ConnectorInstallation.Status.INSTALLED)) {
            installed.add(new Installed(item.getConnectorId(), item.getVersion(), item.getApiVersion(),
                    item.getDisplayName(), item.getSource().name(), item.getSha256(), item.getSizeBytes(),
                    item.getSignerKeyId(), item.getInstalledBy(), item.getInstalledAt(), false,
                    used.contains(item.getConnectorId()), tree(item.getDescriptorJson())));
        }
        var view = catalogView(installed);
        return new Overview(installed, view.entries(), view.error(), view.configured(), settings.allowUpload(),
                settings.allowUnsigned());
    }

    /** Every bundle the signed catalog lists, marked when this instance already has that version. */
    public CatalogView catalogView() {
        var installed = new ArrayList<Installed>();
        registry.builtIn().values().forEach(provider -> installed.add(new Installed(provider.descriptor().id(),
                provider.descriptor().version(), null, null, "BUILT_IN", null, 0, null, null, null, true, false, null)));
        installations.findByStatusOrderByConnectorIdAscInstalledAtDesc(ConnectorInstallation.Status.INSTALLED)
                .forEach(item -> installed.add(new Installed(item.getConnectorId(), item.getVersion(), null, null,
                        item.getSource().name(), null, 0, null, null, null, false, false, null)));
        return catalogView(installed);
    }

    private CatalogView catalogView(List<Installed> installed) {
        var present = new HashSet<String>();
        installed.forEach(item -> present.add(item.id() + "@" + item.version()));
        var available = new ArrayList<Available>();
        String error = null;
        Instant generatedAt = null;
        try {
            var found = catalog.catalog().orElse(null);
            if (found != null) {
                generatedAt = found.generatedAt();
                for (var entry : found.connectors()) {
                    available.add(new Available(entry.id(), entry.version(), entry.apiVersion(), entry.displayName(),
                            entry.sha256(), entry.size(), entry.signerKeyId(),
                            entry.apiVersion() != null && ConnectorApi.supports(entry.apiVersion()),
                            present.contains(entry.id() + "@" + entry.version()), catalog.downloadUrl(entry),
                            entry.descriptor()));
                }
            }
        } catch (IOException | RuntimeException failure) {
            error = failure.getMessage();
        }
        return new CatalogView(settings.catalogUrl() != null, error, generatedAt, available);
    }

    /** Installs (or upgrades to) a catalog version. */
    public Installed installFromCatalog(String id, String version) {
        requireInteractiveAdministrator();
        Catalog.Entry entry;
        try {
            entry = catalog.catalog().orElseThrow(() -> new IllegalArgumentException(
                            "No connector catalog is configured. Upload the bundle instead"))
                    .connectors().stream()
                    .filter(item -> item.id().equals(id) && (version == null || item.version().equals(version)))
                    .max(Comparator.comparing(Catalog.Entry::version, ConnectorVersions::compare))
                    .orElseThrow(() -> new IllegalArgumentException("The catalog has no connector " + id
                            + (version == null ? "" : " " + version)));
            return install(catalog.download(entry), ConnectorInstallation.Source.CATALOG);
        } catch (IOException failure) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, failure.getMessage());
        }
    }

    /** Installs an uploaded bundle. */
    public Installed upload(byte[] bundle) {
        requireInteractiveAdministrator();
        if (!settings.allowUpload()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This deployment only installs connectors from the catalog");
        }
        return install(bundle, ConnectorInstallation.Source.UPLOAD);
    }

    /**
     * Installs the bootstrap bundle shipped with this server, if it is not installed yet. Used when upgrading
     * deployments whose connections already use {@code smb} or {@code s3}.
     */
    public Optional<ConnectorInstallation> installBootstrap(String connectorId) throws BundleException {
        if (registry.isBuiltIn(connectorId)) return Optional.empty();
        if (!installations.findByConnectorIdAndStatus(connectorId, ConnectorInstallation.Status.INSTALLED).isEmpty()) {
            return Optional.empty();
        }
        byte[] bytes = bundles.bootstrapBundle(connectorId).orElse(null);
        if (bytes == null) return Optional.empty();
        VerifiedBundle verified = bundles.verifyBootstrap(bytes);
        return Optional.of(store(verified, bytes, ConnectorInstallation.Source.BOOTSTRAP, "System"));
    }

    /**
     * Brings bootstrap installations in line with the bundles shipped with this server, at startup before any
     * connector loads. Bootstrap bundles are unsigned and trusted only because they ship with Koonj, so they stop
     * loading when a rebuilt or upgraded server ships different bytes. The shipped bundle replaces a bootstrap
     * installation of the same version, and a different shipped version is installed beside the old one.
     * Versions an administrator removed, and versions installed from the catalog or by upload, are left alone.
     */
    public void refreshBootstrap() {
        var connectorIds = installations.findByStatusOrderByConnectorIdAscInstalledAtDesc(ConnectorInstallation.Status.INSTALLED)
                .stream().filter(found -> found.getSource() == ConnectorInstallation.Source.BOOTSTRAP)
                .map(ConnectorInstallation::getConnectorId).distinct().toList();
        for (String connectorId : connectorIds) {
            byte[] bytes = bundles.bootstrapBundle(connectorId).orElse(null);
            if (bytes == null) {
                LOG.warn("This server no longer ships bootstrap connector {}; install it from the catalog or by upload", connectorId);
                continue;
            }
            try {
                VerifiedBundle verified = bundles.verifyBootstrap(bytes);
                var manifest = verified.manifest();
                if (!manifest.id().equals(connectorId)) continue;
                var existing = installations.findByConnectorIdAndVersion(connectorId, manifest.version());
                if (existing.isEmpty()) {
                    var installed = store(verified, bytes, ConnectorInstallation.Source.BOOTSTRAP, "System");
                    AUDIT.info("connector.install id={} version={} sha256={} signer=null source=BOOTSTRAP actor=System",
                            connectorId, installed.getVersion(), installed.getSha256());
                } else if (existing.get().getStatus() == ConnectorInstallation.Status.INSTALLED
                        && existing.get().getSource() == ConnectorInstallation.Source.BOOTSTRAP
                        && !existing.get().getSha256().equals(verified.sha256())) {
                    String previous = existing.get().getSha256();
                    replaceBootstrap(existing.get().getId(), verified, bytes);
                    AUDIT.info("connector.refresh id={} version={} sha256={} previous={} source=BOOTSTRAP actor=System",
                            connectorId, manifest.version(), verified.sha256(), previous);
                }
            } catch (BundleException | RuntimeException failure) {
                LOG.error("Could not refresh bootstrap connector {}: {}", connectorId, failure.getMessage());
            }
        }
    }

    private void replaceBootstrap(UUID installationId, VerifiedBundle verified, byte[] bytes) {
        var manifest = verified.manifest();
        transaction.executeWithoutResult(status -> {
            ConnectorInstallation installation = installations.findById(installationId).orElseThrow();
            // Another node may have refreshed it first.
            if (installation.getSha256().equals(verified.sha256())) return;
            installation.setApiVersion(manifest.apiVersion());
            installation.setDisplayName(manifest.displayName());
            installation.setSha256(verified.sha256());
            installation.setSizeBytes(verified.size());
            installation.setDescriptorJson(manifest.descriptor().toString());
            installation.setInstalledAt(Instant.now());
            installations.saveAndFlush(installation);
            bundleData.deleteById(installationId);
            bundleData.flush();
            bundleData.saveAndFlush(new ConnectorBundleData(installationId, bytes));
        });
        registry.evictResolutions(manifest.id());
    }

    private Installed install(byte[] bytes, ConnectorInstallation.Source source) {
        VerifiedBundle verified;
        try {
            if (bytes.length > ConnectorBundleData.MAX_BYTES) throw new BundleException("The bundle is too large");
            verified = bundles.verify(bytes);
        } catch (BundleException invalid) {
            throw new IllegalArgumentException(invalid.getMessage());
        }
        String id = verified.manifest().id();
        var shipped = registry.builtIn().get(id);
        // A built-in connector is upgraded by a newer bundle; the built-in version stays as the fallback.
        if (shipped != null && ConnectorVersions.compare(verified.manifest().version(), shipped.descriptor().version()) <= 0) {
            throw new IllegalArgumentException("Connector " + id + " " + shipped.descriptor().version()
                    + " is built in. Install a newer version to upgrade it");
        }
        String actor = Objects.requireNonNullElse(JobActor.subject(), "unknown");
        ConnectorInstallation stored = store(verified, bytes, source, actor);
        // Load it now, so a broken bundle is reported to the administrator rather than to the first job.
        try {
            registry.resolve(id, null);
        } catch (IOException failure) {
            remove(stored.getConnectorId(), stored.getVersion());
            throw new IllegalArgumentException("The connector could not be loaded: " + failure.getMessage());
        }
        AUDIT.info("connector.install id={} version={} sha256={} signer={} source={} actor={}", id,
                stored.getVersion(), stored.getSha256(), stored.getSignerKeyId(), source, actor);
        return overview().installed().stream()
                .filter(item -> item.id().equals(id) && item.version().equals(stored.getVersion()))
                .findFirst().orElseThrow();
    }

    private ConnectorInstallation store(VerifiedBundle verified, byte[] bytes, ConnectorInstallation.Source source,
                                        String actor) {
        var manifest = verified.manifest();
        ConnectorInstallation saved = transaction.execute(status -> {
            var existing = installations.findByConnectorIdAndVersion(manifest.id(), manifest.version());
            if (existing.isPresent() && existing.get().getStatus() == ConnectorInstallation.Status.INSTALLED) {
                if (existing.get().getSha256().equals(verified.sha256())) return existing.get();
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Connector " + manifest.id() + " "
                        + manifest.version() + " is already installed with different contents");
            }
            ConnectorInstallation installation = existing.orElseGet(ConnectorInstallation::new);
            installation.setConnectorId(manifest.id());
            installation.setVersion(manifest.version());
            installation.setApiVersion(manifest.apiVersion());
            installation.setDisplayName(manifest.displayName());
            installation.setSha256(verified.sha256());
            installation.setSizeBytes(verified.size());
            installation.setSignerKeyId(verified.signerKeyId());
            installation.setStatus(ConnectorInstallation.Status.INSTALLED);
            installation.setSource(source);
            installation.setDescriptorJson(manifest.descriptor().toString());
            installation.setInstalledBy(actor);
            installation.setInstalledAt(Instant.now());
            ConnectorInstallation result = installations.saveAndFlush(installation);
            bundleData.deleteById(result.getId());
            bundleData.flush();
            bundleData.saveAndFlush(new ConnectorBundleData(result.getId(), bytes));
            return result;
        });
        registry.evictResolutions(manifest.id());
        return saved;
    }

    /**
     * Removes a version, or every version when {@code version} is {@code null}. Refused while storage connections
     * use the connector and no other version would remain to serve them.
     */
    public void remove(String id, String version) {
        requireInteractiveAdministrator();
        var current = installations.findByConnectorIdAndStatus(id, ConnectorInstallation.Status.INSTALLED);
        var removing = current.stream().filter(item -> version == null || item.getVersion().equals(version)).toList();
        if (removing.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Connector " + id + " is not installed");
        boolean lastVersion = removing.size() == current.size();
        // The built-in version of a built-in connector takes over its connections.
        if (lastVersion && !registry.isBuiltIn(id) && connections.existsByConnectorId(id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Storage connections still use connector " + id + ". Remove or retire them first");
        }
        var pinned = projectSettings.findAll().stream().filter(setting -> id.equals(setting.getConnectorId())
                && setting.getPinnedVersion() != null
                && removing.stream().anyMatch(item -> item.getVersion().equals(setting.getPinnedVersion()))).toList();
        if (!pinned.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Projects are pinned to this version of connector " + id);
        }
        transaction.executeWithoutResult(status -> removing.forEach(item -> {
            item.setStatus(ConnectorInstallation.Status.REMOVED);
            installations.save(item);
            bundleData.deleteById(item.getId());
        }));
        registry.evictResolutions(id);
        // Jobs that hold a lease finish first; the class loader is released after them.
        removing.forEach(item -> registry.unload(item.getId()));
        if (lastVersion) {
            transaction.executeWithoutResult(status -> projectSettings.findAll().stream()
                    .filter(setting -> id.equals(setting.getConnectorId())).forEach(projectSettings::delete));
        }
        AUDIT.info("connector.remove id={} versions={} actor={}", id,
                removing.stream().map(ConnectorInstallation::getVersion).toList(), JobActor.subject());
    }

    /** Descriptors of connectors that a project may use, with whether each is enabled there. */
    public record ProjectView(String id, String version, String displayName, boolean builtIn, boolean enabled,
                              String pinnedVersion, List<String> versions, JsonNode descriptor) {}

    public List<ProjectView> forProject(UUID project, boolean enabledOnly) {
        var settingsByConnector = new LinkedHashMap<String, uk.appsthatmatter.koonj.server.entity.ProjectConnector>();
        projectSettings.findByProjectId(project).forEach(setting -> settingsByConnector.put(setting.getConnectorId(), setting));
        var result = new ArrayList<ProjectView>();
        Map<String, List<ConnectorInstallation>> byId = new LinkedHashMap<>();
        installations.findByStatusOrderByConnectorIdAscInstalledAtDesc(ConnectorInstallation.Status.INSTALLED)
                .forEach(item -> byId.computeIfAbsent(item.getConnectorId(), ignored -> new ArrayList<>()).add(item));
        registry.builtIn().values().forEach(provider -> {
            var descriptor = provider.descriptor();
            // Installed bundles of a built-in connector are its upgrades: show the version the project uses.
            var bundled = Objects.requireNonNullElse(byId.remove(descriptor.id()), List.<ConnectorInstallation>of());
            var setting = settingsByConnector.get(descriptor.id());
            String pinned = setting == null ? null : setting.getPinnedVersion();
            ConnectorInstallation chosen;
            try {
                chosen = ConnectorRegistry.select(descriptor.id(), descriptor.version(), bundled, pinned);
            } catch (StorageException pinnedVersionMissing) {
                chosen = null;
            }
            var versions = new ArrayList<String>(List.of(descriptor.version()));
            bundled.forEach(item -> versions.add(item.getVersion()));
            versions.sort(ConnectorVersions::compare);
            result.add(chosen == null
                    ? new ProjectView(descriptor.id(), descriptor.version(), descriptor.displayName(), true, true,
                            pinned, versions, tree(descriptor.toJson()))
                    : new ProjectView(descriptor.id(), chosen.getVersion(), chosen.getDisplayName(), true, true,
                            pinned, versions, tree(chosen.getDescriptorJson())));
        });
        byId.forEach((id, versions) -> {
            var setting = settingsByConnector.get(id);
            boolean enabled = setting != null && setting.isEnabled();
            if (enabledOnly && !enabled) return;
            String pinned = setting == null ? null : setting.getPinnedVersion();
            ConnectorInstallation chosen = versions.stream()
                    .filter(item -> pinned == null || item.getVersion().equals(pinned))
                    .max(Comparator.comparing(ConnectorInstallation::getVersion, ConnectorVersions::compare))
                    .orElse(versions.getFirst());
            result.add(new ProjectView(id, chosen.getVersion(), chosen.getDisplayName(), false, enabled, pinned,
                    versions.stream().map(ConnectorInstallation::getVersion).sorted(ConnectorVersions::compare).toList(),
                    tree(chosen.getDescriptorJson())));
        });
        return result;
    }

    /** Enables or disables a connector for a project, optionally pinning a version. */
    public ProjectView setEnabled(UUID project, String id, boolean enabled, String pinnedVersion) {
        if (registry.isBuiltIn(id)) throw new IllegalArgumentException("Built-in connectors are always enabled");
        var versions = installations.findByConnectorIdAndStatus(id, ConnectorInstallation.Status.INSTALLED);
        if (versions.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Connector " + id + " is not installed");
        if (pinnedVersion != null && versions.stream().noneMatch(item -> item.getVersion().equals(pinnedVersion))) {
            throw new IllegalArgumentException("Connector " + id + " " + pinnedVersion + " is not installed");
        }
        if (!enabled && connections.existsByProjectIdAndConnectorId(project, id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Storage connections in this project use connector " + id + ". Remove them first");
        }
        var setting = projectSettings.findByProjectIdAndConnectorId(project, id).orElseGet(() -> {
            var created = new uk.appsthatmatter.koonj.server.entity.ProjectConnector();
            created.setProjectId(project);
            created.setConnectorId(id);
            return created;
        });
        setting.setEnabled(enabled);
        setting.setPinnedVersion(pinnedVersion);
        projectSettings.saveAndFlush(setting);
        registry.evictResolutions(id);
        AUDIT.info("connector.enable id={} project={} enabled={} pinned={} actor={}", id, project, enabled,
                pinnedVersion, JobActor.subject());
        return forProject(project, false).stream().filter(view -> view.id().equals(id)).findFirst().orElseThrow();
    }

    private void requireInteractiveAdministrator() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getPrincipal() instanceof ApiKeyService.Principal) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Connectors cannot be installed with API keys");
        }
        if (authentication instanceof JwtAuthenticationToken jwt && agentClientId.equals(jwt.getToken().getClaimAsString("azp"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Machine clients cannot install connectors");
        }
    }

    private JsonNode tree(String descriptor) {
        try {
            return json.readTree(descriptor);
        } catch (IOException invalid) {
            throw new IllegalStateException("Invalid connector descriptor", invalid);
        }
    }
}
