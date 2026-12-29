package com.bms.processing.repository;

import com.bms.processing.entity.RecipientGroupEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RecipientGroupRepository extends JpaRepository<RecipientGroupEntity, Long> {

    List<RecipientGroupEntity> findAllByOrderByNameAsc();

    Optional<RecipientGroupEntity> findByNameIgnoreCase(String name);
}
