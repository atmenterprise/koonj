package uk.appsthatmatter.koonj.server.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.util.UUID;

/** A file that a worker is copying from or to a connection with a file limit. {@code TransferThrottle} manages it with SQL. */
@Entity
@Table(name = "transfer_file_slots", indexes = @Index(name = "idx_transfer_file_slot_connection", columnList = "connection_id"))
@Getter
@Setter
public class TransferFileSlot {
    @Id
    private UUID id;
    @Column(nullable = false)
    private UUID connectionId;
    /** The job attempt that copies the file. The slot no longer counts once the attempt ends. */
    @Column(nullable = false)
    private UUID workerAttempt;
}
