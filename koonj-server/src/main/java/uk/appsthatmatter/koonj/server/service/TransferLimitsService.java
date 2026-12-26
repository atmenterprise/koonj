package uk.appsthatmatter.koonj.server.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import uk.appsthatmatter.koonj.server.dto.TransferLimitsRequest;
import uk.appsthatmatter.koonj.server.dto.TransferLimitsResponse;
import uk.appsthatmatter.koonj.server.entity.TransferLimits;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;
import uk.appsthatmatter.koonj.server.repository.TransferLimitsRepository;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Reads and saves the transfer windows of the current project's connections. */
@Service
public class TransferLimitsService {
    private final TransferLimitsRepository limits;
    private final StorageConnectionRepository connections;
    private final TransferThrottle throttle;
    private final TransactionTemplate transaction;

    TransferLimitsService(TransferLimitsRepository limits, StorageConnectionRepository connections, TransferThrottle throttle,
                          TransactionTemplate transaction) {
        this.limits = limits;
        this.connections = connections;
        this.throttle = throttle;
        this.transaction = transaction;
    }

    public List<TransferLimitsResponse> list() {
        return limits.findByProjectId(ProjectScope.id()).stream()
                .map(saved -> response(saved.getConnectionId(), TransferSchedule.parse(saved.getZone(), saved.getWindows()))).toList();
    }

    public TransferLimitsResponse save(UUID connectionId, TransferLimitsRequest request) {
        var schedule = TransferSchedule.parse(request.zone(), request.windows()).checked();
        transaction.executeWithoutResult(status -> {
            connections.findByIdForUpdate(connectionId, ProjectScope.id()).orElseThrow(() ->
                    new ResponseStatusException(HttpStatus.NOT_FOUND, "Storage connection was not found"));
            if (schedule.windows().isEmpty()) {
                limits.deleteById(connectionId);
                return;
            }
            var saved = limits.findById(connectionId).orElseGet(TransferLimits::new);
            saved.setConnectionId(connectionId);
            saved.setProjectId(ProjectScope.id());
            saved.setZone(schedule.zone().getId());
            saved.setWindows(schedule.windows());
            limits.save(saved);
        });
        throttle.reload(connectionId);
        return response(connectionId, schedule);
    }

    private static TransferLimitsResponse response(UUID connectionId, TransferSchedule schedule) {
        Instant now = Instant.now();
        var current = schedule.at(now);
        return new TransferLimitsResponse(connectionId, schedule.zone().getId(), schedule.windows(), new TransferLimitsResponse.Current(
                current.blocked(), current.maxFiles(), current.bytesPerSecond(),
                current.blocked() ? schedule.blockedUntil(now) : schedule.changesAfter(now)));
    }
}
