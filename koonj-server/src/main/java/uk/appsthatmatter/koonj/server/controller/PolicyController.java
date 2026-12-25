package uk.appsthatmatter.koonj.server.controller;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.parameters.P;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uk.appsthatmatter.koonj.server.dto.PageResponse;
import uk.appsthatmatter.koonj.server.dto.PolicyRequest;
import uk.appsthatmatter.koonj.server.dto.PolicyResponse;
import uk.appsthatmatter.koonj.server.security.PermissionRules;
import uk.appsthatmatter.koonj.server.service.PolicyService;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/policies")
@PreAuthorize(PermissionRules.AUTOMATION_VIEW)
public class PolicyController {
    private final PolicyService policies;

    public PolicyController(PolicyService policies) { this.policies = policies; }

    @GetMapping
    @Operation(summary = "List automation policies", description = "List the project's archive and recall policies with their next and latest run.")
    public List<PolicyResponse> list() { return policies.list(); }

    @GetMapping("/{id}")
    @Operation(summary = "Read an automation policy")
    public PolicyResponse get(@PathVariable UUID id) { return policies.get(id); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(PermissionRules.AUTOMATION_CREATE)
    @Operation(summary = "Create an automation policy", description = "Archive or recall matching files on a schedule. Runs at least 15 minutes apart.")
    public PolicyResponse create(@P("request") @Valid @RequestBody PolicyRequest request) { return policies.create(request); }

    @PutMapping("/{id}")
    @PreAuthorize(PermissionRules.AUTOMATION_UPDATE)
    @Operation(summary = "Change an automation policy", description = "A run in progress keeps the settings it started with.")
    public PolicyResponse update(@P("id") @PathVariable UUID id, @P("request") @Valid @RequestBody PolicyRequest request) {
        return policies.update(id, request);
    }

    @PostMapping("/{id}/enabled")
    @PreAuthorize(PermissionRules.AUTOMATION_ENABLE)
    @Operation(summary = "Turn an automation policy on or off", description = "Turning it off does not stop a run in progress.")
    public PolicyResponse enabled(@P("id") @PathVariable UUID id, @P("request") @Valid @RequestBody PolicyRequest.Enabled request) {
        return policies.setEnabled(id, request.enabled());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(PermissionRules.POLICY_MANAGE)
    @Operation(summary = "Delete an automation policy", description = "Deletes its run history too. Its jobs stay in the activity log.")
    public void delete(@PathVariable UUID id) { policies.delete(id); }

    @PostMapping("/{id}/run")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PreAuthorize(PermissionRules.AUTOMATION_START)
    @Operation(summary = "Run an automation policy now", description = "Also works while the policy is off.")
    public PolicyResponse.Run run(@P("id") @PathVariable UUID id) { return policies.run(id); }

    @PostMapping("/preview")
    @PreAuthorize(PermissionRules.AUTOMATION_PREVIEW)
    @Operation(summary = "Try an automation policy", description = "Show which files a rule matches and when it would run. Nothing is transferred.")
    public PolicyResponse.Preview preview(@Valid @RequestBody PolicyRequest.Preview request) { return policies.preview(request); }

    @GetMapping("/channels")
    @Operation(summary = "List notification channels for policies", description = "Names and types only.")
    public List<PolicyResponse.Channel> channels() { return policies.channels(); }

    @GetMapping("/runs")
    @Operation(summary = "List policy runs", description = "Newest first, for one policy or for all.")
    public PageResponse<PolicyResponse.Run> runs(@RequestParam(required = false) UUID policyId,
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "25") @Min(1) @Max(200) int size) {
        return policies.runs(policyId, page, size);
    }

    @GetMapping("/runs/{id}")
    @Operation(summary = "Read a policy run with its jobs")
    public PolicyResponse.RunDetails runDetails(@PathVariable UUID id) { return policies.runDetails(id); }

    @PostMapping("/runs/{id}/stop")
    @PreAuthorize(PermissionRules.AUTOMATION_STOP)
    @Operation(summary = "Stop a policy run", description = "The file being transferred is finished or rolled back first.")
    public PolicyResponse.Run stop(@PathVariable UUID id) { return policies.stop(id); }
}
