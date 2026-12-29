package com.bms.processing.repository;

import com.bms.processing.entity.AppUserEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUserEntity, Long> {

    Optional<AppUserEntity> findBySubject(String subject);

    List<AppUserEntity> findByActiveTrueOrderByDisplayNameAscUsernameAsc();

    @Query("""
            select u from AppUserEntity u
            where u.active = true
              and (lower(coalesce(u.displayName, '')) like lower(concat('%', :query, '%'))
                or lower(coalesce(u.username, '')) like lower(concat('%', :query, '%')))
            order by u.displayName, u.username
            """)
    List<AppUserEntity> search(@Param("query") String query);
}
