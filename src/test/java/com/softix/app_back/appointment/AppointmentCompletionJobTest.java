package com.softix.app_back.appointment;

import com.softix.app_back.shared.time.BusinessClock;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class AppointmentCompletionJobTest {

    @Test
    void leavesYesterdayOpenCountingDaysInTheBusinessTimeZone() {

        // 01:00 UTC on the 11th is still 22:00 on the 10th in Sao Paulo
        Clock clock = Clock.fixed(Instant.parse("2026-03-11T01:00:00Z"), ZoneId.of("America/Sao_Paulo"));
        AppointmentRepository repository = mock(AppointmentRepository.class);

        new AppointmentCompletionJob(repository, new BusinessClock(clock)).completePastAppointments();

        verify(repository).completeEndedBefore(LocalDateTime.of(2026, 3, 9, 0, 0), List.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED));
    }

}
