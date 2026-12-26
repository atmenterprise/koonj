package uk.appsthatmatter.koonj.server.service;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import uk.appsthatmatter.koonj.notification.NotificationChannelRepository;
import uk.appsthatmatter.koonj.server.connector.StoragePaths;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.Totals;
import uk.appsthatmatter.koonj.server.dto.JobResponse;
import uk.appsthatmatter.koonj.server.dto.PageResponse;
import uk.appsthatmatter.koonj.server.dto.PolicyRequest;
import uk.appsthatmatter.koonj.server.dto.PolicyResponse;
import uk.appsthatmatter.koonj.server.entity.AutomationPolicy;
import uk.appsthatmatter.koonj.server.entity.PolicyDefinition;
import uk.appsthatmatter.koonj.server.entity.PolicyRun;
import uk.appsthatmatter.koonj.server.entity.TransferJob;
import uk.appsthatmatter.koonj.server.repository.AutomationPolicyRepository;
import uk.appsthatmatter.koonj.server.repository.PolicyRunRepository;
import uk.appsthatmatter.koonj.server.repository.TransferJobRepository;
import uk.appsthatmatter.koonj.server.security.JobActor;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/** The archive and recall policies of a project. {@link PolicyScheduler} runs them. */
@Service
public class PolicyService {
    private static final int SHOWN_RUNS = 5;
    private static final int SHOWN_SAMPLES = 10;
    private static final int SHOWN_JOBS = 100;
    private final AutomationPolicyRepository policies;
    private final PolicyRunRepository runs;
    private final TransferJobRepository jobs;
    private final NotificationChannelRepository channels;
    private final PolicySelection selection;
    private final PolicyScheduler scheduler;
    private final FileTransferService transfers;
    private final StorageInsightsService insights;

    PolicyService(AutomationPolicyRepository policies, PolicyRunRepository runs, TransferJobRepository jobs,
                  NotificationChannelRepository channels, PolicySelection selection, PolicyScheduler scheduler,
                  FileTransferService transfers, StorageInsightsService insights) {
        this.policies = policies;
        this.runs = runs;
        this.jobs = jobs;
        this.channels = channels;
        this.selection = selection;
        this.scheduler = scheduler;
        this.transfers = transfers;
        this.insights = insights;
    }

    public List<PolicyResponse> list() {
        var latest = runs.latest(ProjectScope.id()).stream().collect(Collectors.toMap(PolicyRun::getPolicyId, run -> run, (first, second) -> first));
        return policies.findByProjectIdOrderByNameAscIdAsc(ProjectScope.id()).stream()
                .map(policy -> PolicyResponse.from(policy, latest.get(policy.getId()))).toList();
    }

    public PolicyResponse get(UUID id) {
        return response(policies.findByIdAndProjectId(id, ProjectScope.id()).orElseThrow(PolicyService::missingPolicy));
    }

    private PolicyResponse response(AutomationPolicy policy) {
        return PolicyResponse.from(policy, runs.findFirstByPolicyIdOrderByCreatedAtDesc(policy.getId()).orElse(null));
    }

    /** Whether a saved policy replaces files with links. Authorization rules use this. */
    public boolean purges(UUID id) {
        return policies.findByIdAndProjectId(id, ProjectScope.id()).filter(policy -> policy.getDefinition().purges()).isPresent();
    }

    @Transactional
    public PolicyResponse create(PolicyRequest request) {
        var policy = new AutomationPolicy();
        policy.setProjectId(ProjectScope.id());
        policy.setOwnerSubject(JobActor.subject());
        policy.setOwnerEmail(JobActor.verifiedEmail());
        policy.setOwnerName(JobActor.displayName() == null ? JobActor.current() : JobActor.displayName());
        return save(policy, request);
    }

    @Transactional
    public PolicyResponse update(UUID id, PolicyRequest request) {
        return save(locked(id), request);
    }

    private PolicyResponse save(AutomationPolicy policy, PolicyRequest request) {
        Instant now = Instant.now();
        var definition = checked(request.definition());
        String cron = request.cron().strip();
        String zone = request.zone().strip();
        var schedule = PolicySchedule.parse(cron, zone).checked(now);
        // Keeps a run that is due at this moment.
        boolean rescheduled = !cron.equals(policy.getCron()) || !zone.equals(policy.getZone()) || request.enabled() != policy.isEnabled();
        policy.setName(request.name().strip());
        policy.setDefinition(definition);
        policy.setCron(cron);
        policy.setZone(zone);
        policy.setEnabled(request.enabled());
        if (rescheduled) policy.setNextRunAt(request.enabled() ? schedule.next(now) : null);
        return response(policies.saveAndFlush(policy));
    }

    private PolicyDefinition checked(PolicyDefinition policy) {
        if (policy.operation() == TransferJob.Operation.SCAN) throw new IllegalArgumentException("A policy archives or recalls files");
        if (policy.minBytes() != null && policy.maxBytes() != null && policy.minBytes() > policy.maxBytes()) {
            throw new IllegalArgumentException("The smallest file size is above the largest");
        }
        String folder = policy.folder() == null ? "" : StoragePaths.selection(policy.folder().strip());
        if (policy.archives()) {
            if (policy.minAgeDays() == null) throw new IllegalArgumentException("Choose how long files must be unused before they are archived");
            if (policy.maxAgeDays() != null) throw new IllegalArgumentException("A maximum age applies to recalls only");
        } else {
            if (folder.isEmpty()) throw new IllegalArgumentException("Choose the folder to recall");
            if (policy.minAgeDays() != null && policy.maxAgeDays() != null && policy.minAgeDays() > policy.maxAgeDays()) {
                throw new IllegalArgumentException("The archive dates exclude every file");
            }
        }
        if (channels.findAllById(policy.channelIds()).size() != policy.channelIds().size()) {
            throw new IllegalArgumentException("Select existing notification channels");
        }
        return policy.normalized(folder.isEmpty() ? null : folder, transfers.checkPolicy(policy));
    }

    @Transactional
    public PolicyResponse setEnabled(UUID id, boolean enabled) {
        var policy = locked(id);
        if (enabled != policy.isEnabled()) {
            policy.setEnabled(enabled);
            policy.setNextRunAt(enabled ? PolicySchedule.parse(policy.getCron(), policy.getZone()).next(Instant.now()) : null);
        }
        return response(policies.saveAndFlush(policy));
    }

    /** Deletes a policy and its run history. Its jobs stay in the activity log. */
    @Transactional
    public void delete(UUID id) {
        var policy = locked(id);
        if (runs.existsByPolicyIdAndStateIn(id, PolicyRun.State.ACTIVE)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This policy is running. Stop the run first.");
        }
        runs.deleteByPolicyId(id);
        policies.delete(policy);
    }

    private AutomationPolicy locked(UUID id) {
        return policies.lock(id, ProjectScope.id()).orElseThrow(PolicyService::missingPolicy);
    }

    public PolicyResponse.Run run(UUID id) { return PolicyResponse.Run.from(scheduler.runNow(id)); }

    public PolicyResponse.Run stop(UUID runId) { return PolicyResponse.Run.from(scheduler.stop(runId)); }

    public PageResponse<PolicyResponse.Run> runs(UUID policyId, int page, int size) {
        var newest = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        var found = policyId == null ? runs.findByProjectId(ProjectScope.id(), newest)
                : runs.findByProjectIdAndPolicyId(ProjectScope.id(), policyId, newest);
        return PageResponse.from(found.map(PolicyResponse.Run::from));
    }

    public PolicyResponse.RunDetails runDetails(UUID id) {
        var run = runs.findByIdAndProjectId(id, ProjectScope.id()).orElseThrow(PolicyService::missingRun);
        return new PolicyResponse.RunDetails(PolicyResponse.Run.from(run),
                jobs.findByProjectIdAndPolicyRunIdOrderByCreatedAtDesc(ProjectScope.id(), id, PageRequest.ofSize(SHOWN_JOBS)).stream()
                        .map(JobResponse::from).toList());
    }

    /** What the policy would do now. It only reads the catalog. */
    @Transactional(readOnly = true)
    public PolicyResponse.Preview preview(PolicyRequest.Preview request) {
        Instant now = Instant.now();
        var policy = checked(request.definition());
        var schedule = PolicySchedule.parse(request.cron(), request.zone()).checked(now);
        var matching = selection.matching(policy, now);
        long files = Objects.requireNonNullElse(policy.maxFiles(), Long.MAX_VALUE);
        long bytes = Objects.requireNonNullElse(policy.maxTransferBytes(), Long.MAX_VALUE);
        var batch = selection.next(policy, now, null, files, bytes);
        UUID mounted = policy.archives() ? policy.sourceConnectionId() : policy.targetConnectionId();
        Instant scanned = jobs.scanHistory(ProjectScope.id()).stream().filter(scan -> scan.getConnectionId().equals(mounted))
                .map(TransferJobRepository.ScanHistory::getCompletedAt).filter(Objects::nonNull).findFirst().orElse(null);
        var accessTimes = !policy.archives() || policy.basis() != FileActivity.ACTIVITY ? null
                : insights.accessTimes(policy.minAgeDays()).stream().filter(source -> source.connectionId().equals(mounted)).findFirst().orElse(null);
        return new PolicyResponse.Preview(matching, new Totals(Math.min(matching.fileCount(), files), Math.min(matching.sizeBytes(), bytes)),
                batch.totals(), selection.blocked(policy, now),
                batch.items().stream().limit(SHOWN_SAMPLES).map(item -> new PolicyResponse.Sample(item.path(), item.sizeBytes())).toList(),
                schedule.upcoming(now, SHOWN_RUNS), scanned, accessTimes);
    }

    public List<PolicyResponse.Channel> channels() {
        return channels.findAll(Sort.by("name", "id")).stream()
                .map(channel -> new PolicyResponse.Channel(channel.getId(), channel.getName(), channel.getType(), channel.isEnabled())).toList();
    }

    static ResponseStatusException missingPolicy() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Policy was not found");
    }

    static ResponseStatusException missingRun() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Policy run was not found");
    }
}
