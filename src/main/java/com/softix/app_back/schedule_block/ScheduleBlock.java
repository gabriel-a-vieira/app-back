package com.softix.app_back.schedule_block;

import com.softix.app_back.company.Company;
import com.softix.app_back.professional.Professional;
import jakarta.persistence.*;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import utils.model.tenant.TenantEntity;

import java.time.LocalDateTime;

/**
 * A dated period in which no bookings are accepted (day off, vacation,
 * holiday, appointment elsewhere). Availability stays the weekly rule; this
 * is the exception to it.
 */
@EqualsAndHashCode(callSuper = true)
@Data
@Entity
@Table(name = "schedule_block")
public class ScheduleBlock extends TenantEntity {

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "company_id", insertable = false, updatable = false)
    private Company company;

    /** Null when the block applies to every professional of the company. */
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "professional_id")
    private Professional professional;

    @Column(name = "start_at", nullable = false)
    private LocalDateTime startAt;

    /** Exclusive: a full-day block ends at 00:00 of the following day. */
    @Column(name = "end_at", nullable = false)
    private LocalDateTime endAt;

    @Column(name = "reason", length = 200)
    private String reason;

}
