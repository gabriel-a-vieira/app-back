package com.softix.app_back.appointment;

import com.softix.app_back.shared.time.BusinessClock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Completes appointments nobody closed. The company has until the end of the
 * following day to mark a no-show; after that the client is assumed to have
 * been attended, and the status can still be corrected by hand.
 *
 * Not lazy: with spring.main.lazy-initialization=true nothing would ever create
 * this bean, and its schedule would never be registered.
 */
@Slf4j
@Component
@Lazy(false)
@RequiredArgsConstructor
class AppointmentCompletionJob {

    private static final List<AppointmentStatus> OPEN_STATUSES = List.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED);

    private final AppointmentRepository appointmentRepository;

    private final BusinessClock businessClock;

    @Scheduled(cron = "0 0 4 * * *", zone = "${app.time-zone:America/Sao_Paulo}")
    void completePastAppointments() {

        LocalDateTime startOfYesterday = businessClock.now().toLocalDate().minusDays(1).atStartOfDay();

        int completed = appointmentRepository.completeEndedBefore(startOfYesterday, OPEN_STATUSES);

        log.info("Agendamentos concluidos automaticamente: {}", completed);

    }

}
