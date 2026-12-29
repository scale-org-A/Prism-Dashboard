package com.bms.processing.repository;

import com.bms.processing.entity.RecipientRefEntity;
import com.bms.processing.entity.RecipientRefEntity.Owner;
import com.bms.processing.service.notification.automation.RecipientKind;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

public interface RecipientRefRepository extends JpaRepository<RecipientRefEntity, Long> {

    List<RecipientRefEntity> findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner ownerType, Long ownerId);

    List<RecipientRefEntity> findByOwnerTypeAndOwnerIdIn(Owner ownerType, Collection<Long> ownerIds);

    /** The owners (rules, escalations, groups) that name a saved group as a recipient. */
    List<RecipientRefEntity> findByKindAndValue(RecipientKind kind, String value);

    @Transactional
    @Modifying
    @Query("delete from RecipientRefEntity r where r.ownerType = :owner and r.ownerId = :ownerId")
    int deleteOf(@Param("owner") Owner owner, @Param("ownerId") Long ownerId);
}
