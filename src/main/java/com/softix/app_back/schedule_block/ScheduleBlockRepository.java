package com.softix.app_back.schedule_block;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ScheduleBlockRepository extends JpaRepository<ScheduleBlock, String> {

    List<ScheduleBlock> findByIdIn(Collection<String> ids);

    List<ScheduleBlock> findByIdInAndCompanyId(Collection<String> ids, String companyId);

    Optional<ScheduleBlock> findByIdAndCompanyId(String id, String companyId);

    @EntityGraph(attributePaths = {"company", "professional", "professional.person"})
    @Query("""
            SELECT b
            FROM ScheduleBlock b
            LEFT JOIN b.company company
            LEFT JOIN b.professional professional
            LEFT JOIN professional.person person
            WHERE (:companyId IS NULL OR b.companyId = :companyId)
            AND b.endAt > :endsAfter
            AND (
                :search IS NULL OR :search = ''
                OR LOWER(person.name) LIKE LOWER(CONCAT('%', :search, '%'))
                OR LOWER(b.reason) LIKE LOWER(CONCAT('%', :search, '%'))
                OR LOWER(company.tradeName) LIKE LOWER(CONCAT('%', :search, '%'))
            )
            """)
    Page<ScheduleBlock> findAdvanced(@Param("companyId") String companyId,
                                     @Param("search") String search,
                                     @Param("endsAfter") LocalDateTime endsAfter,
                                     Pageable pageable);

    /** Blocks touching the period that apply to the professional, company-wide ones included. */
    @Query("""
            SELECT b
            FROM ScheduleBlock b
            LEFT JOIN b.professional professional
            WHERE b.companyId = :companyId
            AND (professional.id IS NULL OR professional.id = :professionalId)
            AND b.startAt < :endAt
            AND b.endAt > :startAt
            """)
    List<ScheduleBlock> findOverlapping(@Param("companyId") String companyId,
                                        @Param("professionalId") String professionalId,
                                        @Param("startAt") LocalDateTime startAt,
                                        @Param("endAt") LocalDateTime endAt);

}
