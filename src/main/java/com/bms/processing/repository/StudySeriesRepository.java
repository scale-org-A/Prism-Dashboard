package com.bms.processing.repository;

import com.bms.processing.entity.StudySeriesEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface StudySeriesRepository extends JpaRepository<StudySeriesEntity, Long> {

    List<StudySeriesEntity> findByStudyIdOrderBySeriesNumberAscIdAsc(Long studyId);

    long countByStudyId(Long studyId);

    /**
     * One statement, no rows loaded: two runs replacing the same study's series at once must not fail because the other
     * already deleted a row this one had read (a derived deleteBy would).
     */
    @Modifying
    @Query("delete from StudySeriesEntity s where s.studyId = :studyId")
    int deleteByStudyId(@Param("studyId") Long studyId);
}
