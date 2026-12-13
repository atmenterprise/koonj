package uk.appsthatmatter.koonj.server.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.TrendPoint;
import uk.appsthatmatter.koonj.server.entity.StaleSnapshot;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public interface StaleSnapshotRepository extends JpaRepository<StaleSnapshot, UUID> {
    /** Daily totals of the project's active sources, or of one of them. */
    @Query("""
            select new uk.appsthatmatter.koonj.server.dto.InsightsResponse$TrendPoint(s.recordedOn,
                sum(s.sourceFiles), sum(s.sourceBytes), sum(s.staleFiles), sum(s.staleBytes))
            from StaleSnapshot s join s.connection c
            where c.projectId = :projectId and c.active = true and c.role <> uk.appsthatmatter.koonj.server.entity.StorageRole.TARGET
                and (:everySource = true or c.id = :connectionId)
                and s.staleDays = :staleDays and s.modifiedOnly = :modifiedOnly and s.recordedOn >= :since
            group by s.recordedOn order by s.recordedOn
            """)
    List<TrendPoint> trend(UUID projectId, boolean everySource, UUID connectionId, int staleDays, boolean modifiedOnly, LocalDate since);

    @Modifying
    @Query("""
            delete from StaleSnapshot s where s.recordedOn = :day
                and s.connection.id in (select c.id from StorageConnection c where c.projectId = :projectId)
            """)
    void deleteDay(UUID projectId, LocalDate day);
}
