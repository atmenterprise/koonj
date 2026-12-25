package uk.appsthatmatter.koonj.server.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import uk.appsthatmatter.koonj.server.entity.ConnectionHealthRecord;

import java.util.List;
import java.util.UUID;

public interface ConnectionHealthRepository extends JpaRepository<ConnectionHealthRecord, UUID> {
    @Query("select h from ConnectionHealthRecord h where h.connection.projectId = :projectId")
    List<ConnectionHealthRecord> inProject(UUID projectId);

    @Modifying
    @Query("update ConnectionHealthRecord h set h.emptySince = null where h.connectionId = :connectionId")
    void clearEmpty(UUID connectionId);
}
