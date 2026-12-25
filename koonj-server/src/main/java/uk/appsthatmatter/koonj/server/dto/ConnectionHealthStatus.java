package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "Last known health of an active storage connection and the age of its catalog")
public record ConnectionHealthStatus(UUID connectionId, String name, State state,
        @Schema(description = "Why the storage is offline. Requires the permission to view storage status") String message,
        Instant checkedAt, Instant offlineSince, Instant emptySince,
        @Schema(description = "When the last successful catalog scan finished") Instant lastScanAt, boolean scanning) {
    public enum State {
        ONLINE,
        OFFLINE,
        /** The storage lists nothing although the catalog has entries for it. */
        EMPTY,
        /** Not checked yet, or on a mount that only transfer workers can reach. */
        UNCHECKED
    }

    public ConnectionHealthStatus withoutMessage() {
        return new ConnectionHealthStatus(connectionId, name, state, null, checkedAt, offlineSince, emptySince, lastScanAt, scanning);
    }
}
