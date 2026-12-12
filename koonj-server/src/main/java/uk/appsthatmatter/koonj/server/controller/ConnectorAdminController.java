package uk.appsthatmatter.koonj.server.controller;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import uk.appsthatmatter.koonj.server.connectorruntime.ConnectorAdministration;
import uk.appsthatmatter.koonj.server.security.PermissionRules;

import java.io.IOException;

/** Instance-wide connector installation. Refused for API keys and machine clients, so not offered over MCP. */
@RestController
@RequestMapping("/api/v1/admin/connectors")
public class ConnectorAdminController {
    private final ConnectorAdministration administration;

    public ConnectorAdminController(ConnectorAdministration administration) {
        this.administration = administration;
    }

    public record InstallRequest(@NotBlank String id, String version) {}

    @GetMapping({"", "/"})
    @Operation(summary = "List connectors", description = "Installed and built-in connectors, with the signed catalog when one is configured.")
    @PreAuthorize(PermissionRules.CONNECTOR_INSTALL)
    public ConnectorAdministration.Overview list() {
        return administration.overview();
    }

    @PostMapping(value = {"", "/"}, consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Install a catalog connector", description = "Downloads, verifies and installs a connector version from the catalog.")
    @PreAuthorize(PermissionRules.CONNECTOR_INSTALL)
    public ConnectorAdministration.Installed install(@RequestBody @jakarta.validation.Valid InstallRequest request) {
        return administration.installFromCatalog(request.id(), request.version());
    }

    @PostMapping(value = {"", "/"}, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a connector bundle", description = "Verifies and installs an uploaded .connector.zip bundle.")
    @PreAuthorize(PermissionRules.CONNECTOR_INSTALL)
    public ConnectorAdministration.Installed upload(@RequestPart("bundle") MultipartFile bundle) throws IOException {
        return administration.upload(bundle.getBytes());
    }

    @PostMapping("/{id}/upgrade")
    @Operation(summary = "Upgrade a connector", description = "Installs the newest (or the given) catalog version. Earlier versions stay until removed.")
    @PreAuthorize(PermissionRules.CONNECTOR_INSTALL)
    public ConnectorAdministration.Installed upgrade(@PathVariable String id, @RequestParam(required = false) String version) {
        return administration.installFromCatalog(id, version);
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Remove a connector", description = "Removes one version, or all versions. Refused while storage connections depend on it.")
    @PreAuthorize(PermissionRules.CONNECTOR_INSTALL)
    public ResponseEntity<Void> remove(@PathVariable String id, @RequestParam(required = false) String version) {
        administration.remove(id, version);
        return ResponseEntity.noContent().build();
    }
}
