package com.softix.app_back.report;

import com.softix.app_back.appointment.Appointment;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface ReportRepository extends Repository<Appointment, String> {

    /** From inclusive, to exclusive. A null professional brings the whole company. */
    @Query("""
            SELECT new com.softix.app_back.report.ReportRow(
                a.id, a.startAt, a.status, a.cancelledBy,
                professional.id, professionalPerson.name,
                client.id, clientPerson.name,
                service.id, service.name, item.price)
            FROM Appointment a
            LEFT JOIN a.professional professional
            LEFT JOIN professional.person professionalPerson
            LEFT JOIN a.client client
            LEFT JOIN client.person clientPerson
            LEFT JOIN AppointmentServiceItem item ON item.appointmentId = a.id
            LEFT JOIN item.serviceOffering service
            WHERE a.companyId = :companyId
            AND (:professionalId IS NULL OR a.professionalId = :professionalId)
            AND a.startAt >= :from
            AND a.startAt < :to
            """)
    List<ReportRow> findRows(@Param("companyId") String companyId,
                             @Param("professionalId") String professionalId,
                             @Param("from") LocalDateTime from,
                             @Param("to") LocalDateTime to);

}
