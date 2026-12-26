package uk.appsthatmatter.koonj.server.controller;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.access.prepost.PreAuthorize;
import uk.appsthatmatter.koonj.server.security.PermissionRules;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import uk.appsthatmatter.koonj.server.dto.*;
import uk.appsthatmatter.koonj.server.security.Permission;
import uk.appsthatmatter.koonj.server.security.RolePermissions;
import uk.appsthatmatter.koonj.server.service.CatalogSyncService;
import uk.appsthatmatter.koonj.server.service.ConnectionHealthService;
import uk.appsthatmatter.koonj.server.service.ConnectionService;
import uk.appsthatmatter.koonj.server.service.TransferLimitsService;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/connections")
public class ConnectionController {
    private final ConnectionService connections;
    private final ConnectionHealthService health;
    private final CatalogSyncService sync;
    private final RolePermissions permissions;
    private final TransferLimitsService transferLimits;

    public ConnectionController(ConnectionService connections, ConnectionHealthService health, CatalogSyncService sync,
                                RolePermissions permissions, TransferLimitsService transferLimits) {
        this.connections = connections;
        this.health = health;
        this.sync = sync;
        this.permissions = permissions;
        this.transferLimits = transferLimits;
    }

    @PostMapping({"", "/"})
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Register a storage connection", description = "Save provider, role, and access settings for a mounted root, SMB share, or S3 bucket.")
    @PreAuthorize(PermissionRules.STORAGE_MANAGE)
    public ConnectionResponse create(@Valid @RequestBody ConnectionRequest request) {
        return connections.create(request);
    }

    @PostMapping("/test")
    @Operation(summary = "Test a new storage connection", description = "Probe the submitted settings before registering a connection.")
    @PreAuthorize(PermissionRules.STORAGE_MANAGE)
    public ConnectionHealth testDraft(@Valid @RequestBody ConnectionRequest request) {
        return connections.testDraft(request);
    }

    @GetMapping({"", "/"})
    @Operation(summary = "List storage connections", description = "Return configured connections and authentication metadata in name order.")
    @PreAuthorize(PermissionRules.STORAGE_MANAGE)
    public List<ConnectionResponse> list() { return connections.list(); }

    @GetMapping("/auth-options")
    @PreAuthorize(PermissionRules.STORAGE_MANAGE)
    public Map<String, Object> authOptions() {
        // Server identities a connection may use. Each is off unless the deployment enables it.
        var identities = new java.util.TreeMap<String, Boolean>();
        for (String mode : java.util.List.of("azure-default-credential", "gcp-adc", "anonymous")) {
            identities.put(mode, connections.allowsIdentity(mode));
        }
        return Map.of("awsDefaultChainAllowed", connections.allowsAwsDefaultChain(),
                "encryptedCredentialsAvailable", connections.encryptedCredentialsAvailable(),
                "identityModes", identities);
    }

    @GetMapping("/aws-external-id")
    @Operation(summary = "Get the Koonj external ID for an AWS role in the selected project")
    @PreAuthorize(PermissionRules.STORAGE_MANAGE)
    public Map<String, String> awsExternalId(@RequestParam String roleArn) {
        return Map.of("externalId", connections.awsExternalId(roleArn));
    }

    @GetMapping("/locations")
    @PreAuthorize(PermissionRules.STORAGE_VIEW)
    public List<StorageLocationStatus> statusLocations() { return connections.statusLocations(); }

    @GetMapping("/health")
    @Operation(summary = "List the last known health of active connections", description = "Returns recorded results without contacting the storage.")
    @PreAuthorize(PermissionRules.CONNECTION_HEALTH)
    public ResponseEntity<List<ConnectionHealthStatus>> health(Authentication authentication) {
        var statuses = health.statuses();
        // Messages can name server paths.
        if (!permissions.allows(authentication, Permission.STORAGE_VIEW)) {
            statuses = statuses.stream().map(ConnectionHealthStatus::withoutMessage).toList();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(statuses);
    }

    @PostMapping("/health/check")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Check active connections in the background", description = "Also queues scans of reachable sources whose catalog may be out of date. Read the results from the health list.")
    @PreAuthorize(PermissionRules.CONNECTION_HEALTH)
    public ConnectionCheckResponse checkHealth(@RequestParam(required = false) UUID connectionId) {
        if (connectionId != null) connections.get(connectionId);
        return new ConnectionCheckResponse(sync.checkInBackground(connectionId));
    }

    @GetMapping("/usage")
    @PreAuthorize(PermissionRules.STORAGE_VIEW)
    @Operation(summary = "Summarize cataloged storage usage across connections")
    public StorageUsage usage() { return connections.storageUsage(); }

    @PutMapping("/{id}")
    @Operation(summary = "Update a storage connection", description = "Replace endpoint and authentication settings.")
    @PreAuthorize(PermissionRules.STORAGE_MANAGE)
    public ConnectionResponse update(@PathVariable UUID id, @Valid @RequestBody ConnectionRequest request) {
        return connections.update(id, request);
    }

    @GetMapping("/transfer-limits")
    @Operation(summary = "List transfer windows", description = "Return the connections that limit or block bulk transfers at set hours, and what applies now.")
    @PreAuthorize(PermissionRules.TRANSFER_LIMITS_VIEW)
    public List<TransferLimitsResponse> transferLimits() { return transferLimits.list(); }

    @PutMapping("/{id}/transfer-limits")
    @Operation(summary = "Set transfer windows", description = "Replace the hours that limit or block bulk transfers on a connection. No windows removes them. Recalls that a user waits for are not limited.")
    @PreAuthorize(PermissionRules.STORAGE_MANAGE)
    public TransferLimitsResponse updateTransferLimits(@PathVariable UUID id, @Valid @RequestBody TransferLimitsRequest request) {
        return transferLimits.save(id, request);
    }

    @PutMapping("/{id}/credentials")
    @Operation(summary = "Rotate an encrypted storage credential without changing the connection")
    @PreAuthorize(PermissionRules.STORAGE_MANAGE)
    public ConnectionResponse rotateCredential(@PathVariable UUID id, @Valid @RequestBody StorageCredentialInput input) {
        return connections.rotateCredential(id, input);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remove a storage connection", description = "Delete a connection that has no catalog references or active jobs.")
    @PreAuthorize(PermissionRules.STORAGE_MANAGE)
    public void delete(@PathVariable UUID id) { connections.delete(id); }

    @GetMapping("/{id}/status")
    @Operation(summary = "Check storage connectivity", description = "Check listing access for an active connection using a read-only probe.")
    @PreAuthorize(PermissionRules.STORAGE_VIEW)
    public ResponseEntity<ConnectionHealth> status(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(connections.connectivity(id));
    }

    @PostMapping("/{id}/test")
    @Operation(summary = "Probe storage access", description = "Check listing access and, for writable roles, create and remove a temporary probe.")
    @PreAuthorize(PermissionRules.STORAGE_MANAGE)
    public ConnectionHealth test(@PathVariable UUID id) { return connections.testConnection(id); }
}
