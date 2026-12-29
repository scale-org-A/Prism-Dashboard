package com.bms.processing.repository;

import com.bms.processing.entity.CaseCorrectionEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.CorrectionStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface CaseCorrectionRepository extends JpaRepository<CaseCorrectionEntity, Long> {

    @Query("select c from CaseCorrectionEntity c where c.caseRecord.id = :caseId order by c.correctionNumber desc")
    List<CaseCorrectionEntity> findHistory(@Param("caseId") Long caseId);

    @Query("select c from CaseCorrectionEntity c where c.caseRecord.id = :caseId and c.status = :status")
    Optional<CaseCorrectionEntity> findByCaseAndStatus(
            @Param("caseId") Long caseId,
            @Param("status") CorrectionStatus status
    );

    @Query("select count(c) > 0 from CaseCorrectionEntity c where c.caseRecord.id = :caseId and c.status = :status")
    boolean existsByCaseAndStatus(
            @Param("caseId") Long caseId,
            @Param("status") CorrectionStatus status
    );

    @Query("select coalesce(max(c.correctionNumber), 0) from CaseCorrectionEntity c where c.caseRecord.id = :caseId")
    int findMaxCorrectionNumber(@Param("caseId") Long caseId);

    @Query("""
            select c.caseRecord.id as caseId, c.status as status, count(c) as total
            from CaseCorrectionEntity c
            where c.caseRecord.id in :caseIds
            group by c.caseRecord.id, c.status
            """)
    List<CorrectionCount> countByCaseAndStatus(@Param("caseIds") Collection<Long> caseIds);

    void deleteByCaseRecord(CaseRecordEntity caseRecord);

    interface CorrectionCount {
        Long getCaseId();

        CorrectionStatus getStatus();

        long getTotal();
    }
}
