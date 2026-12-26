package uk.appsthatmatter.koonj.server.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import uk.appsthatmatter.koonj.server.security.ProjectScope;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import uk.appsthatmatter.koonj.server.connector.*;
import uk.appsthatmatter.koonj.server.dto.*;
import uk.appsthatmatter.koonj.server.entity.*;
import uk.appsthatmatter.koonj.server.repository.*;
import uk.appsthatmatter.koonj.server.storageauth.StorageAuthentication;
import uk.appsthatmatter.koonj.server.storageauth.StorageCredentialEncryption;
import uk.appsthatmatter.koonj.server.storageauth.CredentialTarget;
import uk.appsthatmatter.koonj.server.connectorruntime.ConnectorRegistry;
import uk.appsthatmatter.koonj.server.connectorruntime.LegacyProviders;
import uk.appsthatmatter.koonj.server.connectorruntime.ProjectConnectors;
import uk.appsthatmatter.koonj.server.connectorruntime.StorageConnectors;
import uk.appsthatmatter.koonj.server.storageauth.StorageCredentialFactory;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.descriptor.CredentialKind;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class ConnectionService {
    private static final Logger LOG = LoggerFactory.getLogger(ConnectionService.class);
    private final StorageConnectionRepository connections;
    private final FileMetadataRepository files;
    private final TransferJobRepository jobs;
    /** Options that are part of where a connection's files live. */
    private static final List<String> LOCATION_OPTIONS = List.of("prefix", "region");
    private final StorageConnectors connectors;
    private final ConnectorRegistry registry;
    private final ProjectConnectors projectConnectors;
    private final StorageCredentialFactory credentialFactory;
    private final CatalogAnnotationRepository annotations;
    private final CatalogFavoriteRepository favorites;
    private final StorageAuthentication authentication;
    private final StorageCredentialEncryption encryption;
    private final AutomationPolicyRepository policies;
    private final TransferThrottle throttle;

    ConnectionService(StorageConnectionRepository connections, FileMetadataRepository files,
                             TransferJobRepository jobs, StorageConnectors connectors, ConnectorRegistry registry,
                             ProjectConnectors projectConnectors, StorageCredentialFactory credentialFactory,
                             CatalogAnnotationRepository annotations, CatalogFavoriteRepository favorites,
                             StorageAuthentication authentication, StorageCredentialEncryption encryption,
                             AutomationPolicyRepository policies, TransferThrottle throttle) {
        this.connections = connections;
        this.files = files;
        this.jobs = jobs;
        this.connectors = connectors;
        this.registry = registry;
        this.projectConnectors = projectConnectors;
        this.credentialFactory = credentialFactory;
        this.annotations = annotations;
        this.favorites = favorites;
        this.authentication = authentication;
        this.encryption = encryption;
        this.policies = policies;
        this.throttle = throttle;
    }

    public StorageConnection get(UUID id) {
        return connections.findByIdAndProjectId(id, ProjectScope.id()).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Storage connection was not found"));
    }

    public StorageConnection active(UUID id) {
        StorageConnection connection = get(id);
        if (!connection.isActive()) throw new IllegalArgumentException("Storage connection is inactive");
        return connection;
    }

    public List<ConnectionResponse> list() {
        return connections.findByProjectIdOrderByNameAsc(ProjectScope.id()).stream().map(connection -> ConnectionResponse.from(connection, view(connection))).toList();
    }

    public List<StorageLocationStatus> statusLocations() {
        return connections.findByProjectIdOrderByNameAsc(ProjectScope.id()).stream().map(connection -> StorageLocationStatus.from(connection, view(connection))).toList();
    }

    public List<CatalogLocationResponse> catalogLocations() {
        return connections.findByProjectIdOrderByNameAsc(ProjectScope.id()).stream().map(connection -> {
            boolean archiveTarget;
            try {
                archiveTarget = connectors.resolve(connection).archiveTarget();
            } catch (StorageException unavailable) {
                archiveTarget = false;
            }
            var view = view(connection);
            return new CatalogLocationResponse(connection.getId(), connection.getName(), connection.getConnectorId(),
                    connection.getPreset(), view == null ? connection.getConnectorId() : view.presetName(),
                    view == null ? null : view.storageKind(), connection.getProviderType(), connection.getRole(),
                    archiveTarget ? connection.getBasePathOrBucket() : null, connection.isActive());
        }).toList();
    }

    @Transactional
    public ConnectionResponse create(ConnectionRequest request) {
        var connection = new StorageConnection();
        connection.setProjectId(ProjectScope.id());
        var descriptor = applySettings(connection, request);
        if (connection.getAuthMode() == StorageAuthMode.ENCRYPTED_CREDENTIALS) {
            requireSubmittedCredentials(request.credentials());
            // Bind the credential to its final ID before Hibernate captures the insert state.
            connection.setId(UUID.randomUUID());
            replaceCredential(connection, descriptor, request.credentials());
        }
        var created = connections.saveAndFlush(connection);
        return ConnectionResponse.from(created, view(created));
    }

    @Transactional
    public ConnectionResponse update(UUID id, ConnectionRequest request) {
        StorageConnection existing = storageForUpdate(id);
        requireIdle(id);
        boolean migrating = existing.getAuthMode() == StorageAuthMode.MIGRATION_REQUIRED;
        Draft draft = draft(existing, request);
        boolean reclassifyingS3 = migrating && LegacyProviders.S3.equals(existing.getConnectorId())
                && "aws".equals(existing.getPreset()) && existing.getEndpointUrl() != null
                && LegacyProviders.S3.equals(draft.connectorId()) && "custom".equals(draft.preset());
        Map<String, Object> previousOptions = existing.getOptions() == null ? Map.of() : existing.getOptions();
        if (referenced(id) && ((!reclassifyingS3 && (!existing.getConnectorId().equals(draft.connectorId())
                        || draft.preset() != null && !draft.preset().equals(existing.getPreset())))
                || !existing.getBasePathOrBucket().equals(request.basePathOrBucket())
                || !Objects.equals(existing.getEndpointUrl(), optional(request.endpointUrl()))
                || LOCATION_OPTIONS.stream().anyMatch(option ->
                        !Objects.equals(previousOptions.get(option), draft.options().get(option))))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Register a new connection to change the storage location of cataloged files");
        }
        CredentialTarget previousTarget = CredentialTarget.from(existing);
        var descriptor = applySettings(existing, request);
        if (existing.getAuthMode() == StorageAuthMode.ENCRYPTED_CREDENTIALS) {
            if (request.credentials() != null) {
                checkProbe(existing, request.credentials());
                replaceCredential(existing, descriptor, request.credentials());
            } else if (existing.getCredentialEnvelope() == null || !previousTarget.equals(CredentialTarget.from(existing))) {
                throw new IllegalArgumentException("Enter new credentials for this storage target");
            }
        } else {
            existing.setCredentialEnvelope(null);
            existing.setCredentialKind(null);
            if (migrating) checkProbe(existing, null);
        }
        var saved = connections.saveAndFlush(existing);
        registry.evict(id);
        return ConnectionResponse.from(saved, view(saved));
    }

    @Transactional
    public ConnectionResponse rotateCredential(UUID id, StorageCredentialInput input) {
        StorageConnection existing = storageForUpdate(id);
        if (existing.getAuthMode() != StorageAuthMode.ENCRYPTED_CREDENTIALS) {
            throw new IllegalArgumentException("Select encrypted credentials before rotating this connection");
        }
        requireEncryption();
        ConnectorDescriptor descriptor;
        try {
            descriptor = registry.descriptor(existing);
        } catch (StorageException unavailable) {
            throw new IllegalArgumentException(unavailable.getMessage());
        }
        credentialKind(descriptor, input);
        checkProbe(existing, input);
        replaceCredential(existing, descriptor, input);
        var saved = connections.saveAndFlush(existing);
        registry.evict(id);
        return ConnectionResponse.from(saved, view(saved));
    }

    private void checkProbe(StorageConnection connection, StorageCredentialInput input) {
        ConnectionHealth verification = probe(connection, input);
        if (!verification.healthy()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, verification.message());
        }
    }

    private void replaceCredential(StorageConnection connection, ConnectorDescriptor descriptor, StorageCredentialInput input) {
        connection.setCredentialKind(credentialKind(descriptor, input));
        connection.setCredentialEnvelope(encryption.encrypt(CredentialTarget.from(connection), input.resolvedFields()));
        LOG.info("Encrypted storage credential prepared project={} connection={}", connection.getProjectId(), connection.getId());
    }

    private void requireEncryption() {
        if (!encryption.enabled()) throw new IllegalArgumentException("Configure a storage credential wrapping key for this deployment");
    }

    private static void requireSubmittedCredentials(StorageCredentialInput input) {
        if (input == null) throw new IllegalArgumentException("Enter the storage credentials");
    }

    @Transactional
    public void delete(UUID id) {
        StorageConnection connection = storageForUpdate(id);
        requireIdle(id);
        if (policies.findByProjectIdOrderByNameAscIdAsc(ProjectScope.id()).stream().anyMatch(policy -> policy.getDefinition().uses(id))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Connection is used by an automation policy. Delete the policy first.");
        }
        if (referenced(id)) throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Connection is referenced by the catalog. Set active to false to retire it.");
        annotations.deleteByConnectionId(id);
        favorites.deleteByConnectionId(id);
        throttle.remove(id);
        connections.delete(connection);
        registry.evict(id);
    }

    private StorageConnection storageForUpdate(UUID id) {
        return connections.findByIdForUpdate(id, ProjectScope.id()).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Storage connection was not found"));
    }

    private boolean referenced(UUID id) {
        return files.existsByConnectionIdOrTargetConnectionId(id, id);
    }

    private void requireIdle(UUID id) {
        if (jobs.countActive(id, List.of(TransferJob.Status.PENDING, TransferJob.Status.RUNNING, TransferJob.Status.PAUSING,
                TransferJob.Status.PAUSED, TransferJob.Status.STOPPING)) != 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Connection has an active job");
        }
    }

    public ConnectionHealth connectivity(UUID id) {
        StorageConnection connection = get(id);
        if (!connection.isActive()) return new ConnectionHealth(id, false, "Connection is inactive");
        StorageConnector connector;
        try {
            connector = connectors.resolve(connection);
            connector.checkConnectivity(connection);
        } catch (IOException | RuntimeException failure) {
            LOG.error("Connectivity check failed for storage connection {} ({})", id, failure.getClass().getName());
            return new ConnectionHealth(id, false, StorageErrors.describe(failure));
        }
        StorageCapacity capacity;
        try {
            capacity = connector.capacity(connection).orElse(null);
        } catch (IOException | RuntimeException failure) {
            LOG.warn("Capacity check failed for storage connection {} ({})", id, failure.getClass().getName());
            capacity = null;
        }
        return new ConnectionHealth(id, true, "Storage is reachable and can be listed", capacity);
    }

    @Transactional(readOnly = true)
    public StorageUsage storageUsage() {
        return new StorageUsage(files.storageFootprints(ProjectScope.id()), files.reclaimedStorage(ProjectScope.id()));
    }

    public long catalogedItems() {
        return files.countByConnectionProjectIdAndStorageStateNot(ProjectScope.id(), StorageState.PURGED_LOCAL);
    }

    public boolean allowsAwsDefaultChain() {
        return authentication.allowsDefaultChain();
    }

    /** Whether connections may use a connector identity mode such as {@code gcp-adc}. */
    public boolean allowsIdentity(String mode) {
        return authentication.allowsIdentity(mode);
    }

    public boolean encryptedCredentialsAvailable() {
        return encryption.enabled();
    }

    public String awsExternalId(String roleArn) {
        return authentication.externalId(ProjectScope.id(), roleArn);
    }

    public ConnectionHealth testConnection(UUID id) {
        return probe(get(id), null);
    }

    public ConnectionHealth testDraft(ConnectionRequest request) {
        var connection = new StorageConnection();
        connection.setProjectId(ProjectScope.id());
        applySettings(connection, request);
        if (connection.getAuthMode() == StorageAuthMode.ENCRYPTED_CREDENTIALS) {
            requireSubmittedCredentials(request.credentials());
        }
        return probe(connection, request.credentials());
    }

    private ConnectionHealth probe(StorageConnection connection, StorageCredentialInput input) {
        try {
            var connector = connectors.resolve(connection);
            if (input != null) {
                connector.testConnection(connection, CredentialMaterial.secrets(input.resolvedKind(), input.resolvedFields()));
            } else if (connection.getId() == null || connection.getAuthMode() == StorageAuthMode.MIGRATION_REQUIRED) {
                try (var stored = credentialFactory.create(connection)) {
                    connector.testConnection(connection, stored.material());
                }
            } else {
                connector.testConnection(connection);
            }
            return new ConnectionHealth(connection.getId(), true, "Storage access verified");
        } catch (IOException | RuntimeException failure) {
            LOG.error("Storage access test failed for connector {} and connection {} ({})",
                    connection.getConnectorId(), connection.getId(), failure.getClass().getName());
            return new ConnectionHealth(connection.getId(), false, StorageErrors.describe(failure));
        }
    }

    /** The connector's name for this connection's preset and its storage kind, or {@code null} if not installed. */
    private ConnectorView view(StorageConnection connection) {
        try {
            var descriptor = registry.descriptor(connection);
            var preset = descriptor.preset(connection.getPreset());
            return new ConnectorView(preset == null ? descriptor.displayName() : preset.displayName(),
                    descriptor.capabilities().kind().name());
        } catch (StorageException | RuntimeException unavailable) {
            return null;
        }
    }

    /** Maps a request onto the connector model, translating the legacy provider type and S3 fields. */
    private Draft draft(StorageConnection existing, ConnectionRequest request) {
        String connectorId = request.connectorId();
        String preset = request.preset();
        var options = new LinkedHashMap<String, Object>();
        if (request.options() != null) {
            request.options().forEach((name, value) -> {
                if (value != null && !(value instanceof String text && text.isBlank())) options.put(name, value);
            });
        }
        boolean legacyFields = request.region() != null || request.objectPrefix() != null
                || request.pathStyleAccessEnabled() != null;
        if (request.providerType() != null) {
            var mapping = LegacyProviders.of(request.providerType());
            if (connectorId != null && !connectorId.equals(mapping.connectorId())
                    || preset != null && !preset.equals(mapping.preset())) {
                throw new IllegalArgumentException("The provider type does not match the connector and preset");
            }
            connectorId = mapping.connectorId();
            preset = mapping.preset();
            if (LegacyProviders.S3.equals(connectorId)) {
                if (optional(request.region()) != null) options.put("region", request.region());
                if (request.objectPrefix() != null) options.put("prefix", prefix(request.objectPrefix()));
                boolean pathStyle = request.pathStyleAccessEnabled() != null ? request.pathStyleAccessEnabled()
                        : existing.getConnectorId() == null || !Boolean.FALSE.equals(existing.getOptions().get("pathStyle"));
                options.put("pathStyle", pathStyle);
            } else if (optional(request.region()) != null || request.objectPrefix() != null) {
                throw new IllegalArgumentException("Mounted storage accepts only filesystem settings");
            }
        } else if (legacyFields) {
            throw new IllegalArgumentException("Send region, prefix and path style as connector options");
        }
        if (connectorId == null) throw new IllegalArgumentException("Select a storage connector");
        if (options.get("prefix") instanceof String text) options.put("prefix", prefix(text));
        return new Draft(connectorId, preset, options);
    }

    private record Draft(String connectorId, String preset, Map<String, Object> options) {}

    private ConnectorDescriptor applySettings(StorageConnection connection, ConnectionRequest request) {
        Draft draft = draft(connection, request);
        UUID project = connection.getProjectId();
        if (!registry.isBuiltIn(draft.connectorId()) && !projectConnectors.enabled(project, draft.connectorId())) {
            throw new IllegalArgumentException("Connector " + draft.connectorId() + " is not enabled for this project");
        }
        ConnectorDescriptor descriptor;
        try {
            descriptor = registry.resolve(draft.connectorId(), project).descriptor();
        } catch (StorageException unavailable) {
            throw new IllegalArgumentException(unavailable.getMessage());
        }
        var preset = descriptor.preset(draft.preset());
        if (preset == null) throw new IllegalArgumentException("Select a preset of the " + descriptor.displayName() + " connector");
        String prefix = draft.options().get("prefix") instanceof String text ? text : null;
        StorageCredentialInput input = request.credentials();
        authentication.configure(connection, new StorageAuthentication.Settings(draft.connectorId(), preset.id(),
                optional(request.endpointUrl()), prefix, request.authMode(), optional(request.identityMode()),
                request.secretRef(), request.awsRoleArn(), input != null), descriptor);
        if (connection.getAuthMode() == StorageAuthMode.ENCRYPTED_CREDENTIALS) requireEncryption();
        if (input != null) credentialKind(descriptor, input);

        connection.setName(request.name());
        connection.setConnectorId(draft.connectorId());
        connection.setPreset(preset.id());
        connection.setProviderType(LegacyProviders.type(draft.connectorId(), preset.id()).orElse(null));
        connection.setOptions(new LinkedHashMap<>(draft.options()));
        connection.setRole(request.role());
        connection.setBasePathOrBucket(request.basePathOrBucket());
        connection.setEndpointUrl(optional(request.endpointUrl()));
        if (request.active() != null) connection.setActive(request.active());

        CredentialMaterial material = switch (connection.getAuthMode()) {
            case HOST_IDENTITY -> CredentialMaterial.none();
            case AWS_DEFAULT_CHAIN -> CredentialMaterial.identity(StorageAuthentication.AWS_DEFAULT_CHAIN);
            case CONNECTOR_IDENTITY -> CredentialMaterial.identity(connection.getIdentityMode());
            default -> null;
        };
        var problems = descriptor.validate(storageConfig(connection), material);
        if (problems.isEmpty()) {
            try {
                problems = registry.resolve(draft.connectorId(), project).provider().validate(storageConfig(connection), material);
            } catch (StorageException unavailable) {
                throw new IllegalArgumentException(unavailable.getMessage());
            }
        }
        if (!problems.isEmpty()) throw new IllegalArgumentException(String.join("; ", problems));
        return descriptor;
    }

    private static uk.appsthatmatter.storage.connector.api.config.ConnectionConfig storageConfig(StorageConnection connection) {
        return new uk.appsthatmatter.storage.connector.api.config.ConnectionConfig(null, connection.getPreset(),
                connection.getBasePathOrBucket(), connection.getEndpointUrl(), connection.getOptions(),
                uk.appsthatmatter.storage.connector.api.config.AccessRole.READ_WRITE);
    }

    /** Checks submitted credentials against the connector's credential kind and returns the kind. */
    private static String credentialKind(ConnectorDescriptor descriptor, StorageCredentialInput input) {
        String kind = input.resolvedKind();
        CredentialKind declared = descriptor.credentialKind(kind);
        if (declared == null) throw new IllegalArgumentException("The connector does not accept " + kind + " credentials");
        var problems = declared.fields().validate(input.resolvedFields());
        if (!problems.isEmpty()) throw new IllegalArgumentException(String.join("; ", problems));
        return kind;
    }

    private static String prefix(String value) {
        if (value == null) return null;
        String prefix = value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
        if (prefix.isBlank()) throw new IllegalArgumentException("Enter a relative object prefix");
        StoragePaths.requireSafe(prefix);
        return prefix;
    }

    private static String optional(String value) { return value == null || value.isBlank() ? null : value; }
}
