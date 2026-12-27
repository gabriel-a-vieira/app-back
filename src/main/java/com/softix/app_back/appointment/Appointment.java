package com.softix.app_back.appointment;

import com.softix.app_back.client.Client;
import com.softix.app_back.professional.Professional;
import jakarta.persistence.*;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import utils.model.tenant.TenantEntity;

import java.time.LocalDateTime;

@EqualsAndHashCode(callSuper = true)
@Data
@Entity
@Table(name = "appointment")
public class Appointment extends TenantEntity {

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id")
    private Client client;

    @Column(name = "client_id", length = 38, insertable = false, updatable = false)
    private String clientId;

    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "professional_id")
    private Professional professional;

    @Column(name = "professional_id", length = 38, insertable = false, updatable = false)
    private String professionalId;

    @Column(name = "start_at", nullable = false)
    private LocalDateTime startAt;

    @Column(name = "end_at", nullable = false)
    private LocalDateTime endAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private AppointmentStatus status = AppointmentStatus.SCHEDULED;

    @Column(name = "notes", length = 2000)
    private String notes;

    @Column(name = "prefers_silence", nullable = false)
    private Boolean prefersSilence = false;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    /** Null on appointments cancelled before this was recorded. */
    @Enumerated(EnumType.STRING)
    @Column(name = "cancelled_by", length = 20)
    private CancelledBy cancelledBy;

    @Column(name = "cancelled_by_user_id", length = 38)
    private String cancelledByUserId;

    /** Keeps the original author when the appointment was already cancelled. */
    public void cancel(CancelledBy cancelledBy, String userId, LocalDateTime cancelledAt) {

        if (status == AppointmentStatus.CANCELLED) {
            return;
        }

        this.status = AppointmentStatus.CANCELLED;
        this.cancelledBy = cancelledBy;
        this.cancelledByUserId = userId;
        this.cancelledAt = cancelledAt;

    }

    /** Moves to any status other than cancelled, forgetting a previous cancellation. */
    public void changeStatus(AppointmentStatus status) {

        this.status = status;
        this.cancelledBy = null;
        this.cancelledByUserId = null;
        this.cancelledAt = null;

    }

}