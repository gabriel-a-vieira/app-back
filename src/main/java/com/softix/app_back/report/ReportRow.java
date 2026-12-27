package com.softix.app_back.report;

import com.softix.app_back.appointment.AppointmentStatus;
import com.softix.app_back.appointment.CancelledBy;

import java.time.LocalDateTime;

/** One service of one appointment; an appointment without services comes as a single row with a null service. */
public record ReportRow(String appointmentId,
                        LocalDateTime startAt,
                        AppointmentStatus status,
                        CancelledBy cancelledBy,
                        String professionalId,
                        String professionalName,
                        String clientId,
                        String clientName,
                        String serviceId,
                        String serviceName,
                        Double price) {
}
