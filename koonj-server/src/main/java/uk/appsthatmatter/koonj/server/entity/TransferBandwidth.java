package uk.appsthatmatter.koonj.server.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** Shares a connection's bandwidth between workers. {@code TransferThrottle} updates it with SQL. */
@Entity
@Table(name = "transfer_bandwidth")
@Getter
@Setter
public class TransferBandwidth {
    @Id
    private UUID connectionId;
    /** When the bytes moved so far are paid for at the limit's rate. */
    @Column(nullable = false)
    private Instant nextFree;
}
