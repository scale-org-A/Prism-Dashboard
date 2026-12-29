package com.bms.processing.repository;

import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.model.OrderStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PatientOrderRepository extends JpaRepository<PatientOrderEntity, Long> {

    List<PatientOrderEntity> findByCaseRecordIdOrderByRequestedAtDesc(Long caseRecordId);

    /** Takes the row lock, so a file upload and "send to BMS" on the same order are decided one after the other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from PatientOrderEntity o where o.id = :id")
    Optional<PatientOrderEntity> findByIdForUpdate(@Param("id") Long id);

    List<PatientOrderEntity> findByStatusInOrderByDueAtAsc(Collection<OrderStatus> statuses);

    List<PatientOrderEntity> findByStatusInAndDueAtBefore(Collection<OrderStatus> statuses, Instant before);

    List<PatientOrderEntity> findByStatusInAndDueAtBetween(Collection<OrderStatus> statuses, Instant from, Instant to);

    /** Completed or cancelled orders that finished before the cutoff (for the ZIP retention policy). */
    @Query("select o from PatientOrderEntity o where (o.status = com.bms.processing.model.OrderStatus.COMPLETED and o.completedAt < :cutoff) "
            + "or (o.status = com.bms.processing.model.OrderStatus.CANCELLED and o.cancelledAt < :cutoff)")
    List<PatientOrderEntity> findFinishedBefore(@Param("cutoff") Instant cutoff);

    long countByCaseRecordIdAndStatusIn(Long caseRecordId, Collection<OrderStatus> statuses);

    @Query("select o.id from PatientOrderEntity o where o.caseRecordId = :caseId")
    List<Long> idsForCase(@Param("caseId") Long caseId);

    @Transactional
    @Modifying
    @Query("delete from PatientOrderEntity o where o.caseRecordId = :caseId")
    int deleteByCaseId(@Param("caseId") Long caseId);
}
