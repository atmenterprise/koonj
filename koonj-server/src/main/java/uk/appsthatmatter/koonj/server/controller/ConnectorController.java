package uk.appsthatmatter.koonj.server.controller;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import uk.appsthatmatter.koonj.server.connectorruntime.ConnectorAdministration;
import uk.appsthatmatter.koonj.server.security.PermissionRules;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

import java.util.List;

/** The connectors a project can use, and which of the installed ones are enabled there. */
@RestController
@RequestMapping("/api/v1/connectors")
public class ConnectorController {
    private final ConnectorAdministration administration;

    public ConnectorController(ConnectorAdministration administration) {
        this.administration = administration;
    }

    public record EnableRequest(boolean enabled, String pinnedVersion) {}

    @GetMapping({"", "/"})
    @Operation(summary = "List project connectors", description = "Built-in connectors and installed connectors with their descriptors. Pass enabledOnly to list only those usable for new connections.")
    @PreAuthorize(PermissionRules.CATALOG_VIEW)
    public List<ConnectorAdministration.ProjectView> list(@RequestParam(defaultValue = "false") boolean enabledOnly) {
        return administration.forProject(ProjectScope.id(), enabledOnly);
    }

    @GetMapping("/catalog")
    @Operation(summary = "Browse the connector catalog", description = "Every bundle the signed catalog lists, every version, with its download URL (for example a GitHub release asset) and whether this instance has it installed. Browsers download bundles directly from that URL.")
    @PreAuthorize(PermissionRules.CATALOG_VIEW)
    public ConnectorAdministration.CatalogView catalog() {
        return administration.catalogView();
    }

    @PutMapping("/{id}/enabled")
    @Operation(summary = "Enable a connector for this project", description = "Optionally pins an installed version.")
    @PreAuthorize(PermissionRules.CONNECTOR_ENABLE)
    public ConnectorAdministration.ProjectView enable(@PathVariable String id, @RequestBody EnableRequest request) {
        return administration.setEnabled(ProjectScope.id(), id, request.enabled(), request.pinnedVersion());
    }
}
