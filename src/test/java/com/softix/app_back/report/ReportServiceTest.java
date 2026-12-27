package com.softix.app_back.report;

import com.softix.app_back.appointment.AppointmentStatus;
import com.softix.app_back.appointment.CancelledBy;
import com.softix.app_back.config.JWTUserData;
import com.softix.app_back.professional.Professional;
import com.softix.app_back.professional.ProfessionalRepository;
import com.softix.app_back.shared.time.BusinessClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static com.softix.app_back.appointment.AppointmentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReportServiceTest {

    private static final LocalDate MAR_1 = LocalDate.of(2026, 3, 1);
    private static final LocalDate MAR_31 = LocalDate.of(2026, 3, 31);

    private final ReportRepository repository = mock(ReportRepository.class);
    private final ProfessionalRepository professionalRepository = mock(ProfessionalRepository.class);

    /** 10/03/2026 12:00 in Sao Paulo. */
    private final ReportService service = new ReportService(repository, professionalRepository,
            new BusinessClock(Clock.fixed(Instant.parse("2026-03-10T15:00:00Z"), ZoneId.of("America/Sao_Paulo"))));

    @BeforeEach
    void companyAdminByDefault() {
        authenticate("COMPANY_ADMIN", "c1");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void authenticate(String role, String companyId) {
        JWTUserData user = JWTUserData.builder().userId("u1").companyId(companyId).role(role).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
    }

    private static ReportRow row(String id, int day, AppointmentStatus status, String professional, String service, Double price) {
        return new ReportRow(id, LocalDateTime.of(2026, 3, day, 9, 0), status, status == CANCELLED ? CancelledBy.CLIENT : null,
                professional, "Prof " + professional, "client", "Cliente", service, "Serviço " + service, price);
    }

    private void march(ReportRow... rows) {
        when(repository.findRows("c1", null, MAR_1.atStartOfDay(), LocalDate.of(2026, 4, 1).atStartOfDay())).thenReturn(List.of(rows));
    }

    @Test
    void sumsEachAppointmentOnceAndSeparatesRealizedFromExpected() {

        march(row("a", 2, COMPLETED, "p1", "s1", 40.0),
                row("a", 2, COMPLETED, "p1", "s2", 20.10),
                row("b", 3, COMPLETED, "p2", "s1", 100.0),
                row("c", 9, SCHEDULED, "p1", "s1", 40.0),
                row("d", 20, CONFIRMED, "p1", "s1", 40.0),
                row("e", 4, NO_SHOW, "p2", "s1", 40.0),
                row("f", 5, CANCELLED, "p2", "s1", 40.0));

        ReportOverviewDTO report = service.overview(MAR_1, MAR_31, null, null);

        assertThat(report.revenue().realized()).isEqualByComparingTo("160.10");
        assertThat(report.revenue().expected()).isEqualByComparingTo("80");
        assertThat(report.revenue().completedCount()).isEqualTo(2);
        assertThat(report.revenue().averageTicket()).isEqualByComparingTo("80.05");
        assertThat(report.revenue().awaitingOutcomeCount()).isEqualTo(1);
        assertThat(report.revenue().series()).hasSize(31);
        assertThat(report.revenue().series().get(1).realized()).isEqualByComparingTo("60.10");

        assertThat(report.professionals()).extracting("id").containsExactly("p2", "p1");
        assertThat(report.professionals().get(0).noShowCount()).isEqualTo(1);

        assertThat(report.services()).extracting("id").containsExactly("s1", "s2");
        assertThat(report.services().get(0).quantity()).isEqualTo(2);

        assertThat(report.losses().noShowRate()).isEqualTo(1 / 3d);
        assertThat(report.losses().cancellationRate()).isEqualTo(1 / 6d);
        assertThat(report.losses().cancelledByClient()).isEqualTo(1);
        assertThat(report.losses().clients()).singleElement().extracting("noShowCount").isEqualTo(1L);
    }

    @Test
    void anEmptyPeriodHasNoDivisionByZero() {

        ReportOverviewDTO report = service.overview(MAR_1, MAR_31, null, null);

        assertThat(report.revenue().averageTicket()).isZero();
        assertThat(report.losses().noShowRate()).isZero();
        assertThat(report.losses().cancellationRate()).isZero();
    }

    @Test
    void aRunningPeriodIsComparedUpToTheSamePointOfThePreviousOne() {

        var previous = service.overview(MAR_1, MAR_31, null, null).revenue().previous();

        assertThat(previous.dateFrom()).isEqualTo("2026-02-01");
        assertThat(previous.dateTo()).isEqualTo("2026-02-10");
    }

    @Test
    void finishedPeriodsAreComparedWithTheWholePreviousOne() {

        var month = service.overview(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28), null, null).revenue().previous();
        assertThat(month.dateFrom()).isEqualTo("2026-01-01");
        assertThat(month.dateTo()).isEqualTo("2026-01-31");

        var week = service.overview(LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 8), null, null).revenue().previous();
        assertThat(week.dateFrom()).isEqualTo("2026-02-23");
        assertThat(week.dateTo()).isEqualTo("2026-03-01");
    }

    @Test
    void aFuturePeriodHasNothingToCompareWith() {
        assertThat(service.overview(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 4, 30), null, null).revenue().previous()).isNull();
    }

    @Test
    void longPeriodsAreGroupedByMonth() {

        var revenue = service.overview(LocalDate.of(2026, 1, 15), MAR_31, null, null).revenue();

        assertThat(revenue.monthly()).isTrue();
        assertThat(revenue.series()).extracting("date").containsExactly(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), MAR_1);
    }

    @Test
    void aProfessionalOnlySeesTheirOwnAppointmentsWhateverIsRequested() {

        authenticate("PROFESSIONAL", "c1");
        Professional own = new Professional();
        own.setId("own");
        when(professionalRepository.findByCompanyIdAndUserId("c1", "u1")).thenReturn(Optional.of(own));

        service.overview(MAR_1, MAR_31, "c2", "someone-else");

        verify(repository).findRows("c1", "own", MAR_1.atStartOfDay(), LocalDate.of(2026, 4, 1).atStartOfDay());
        verify(repository).findRows("c1", "own", LocalDate.of(2026, 2, 1).atStartOfDay(), LocalDate.of(2026, 2, 11).atStartOfDay());
    }

    @Test
    void anUnlinkedProfessionalSeesNothing() {

        authenticate("PROFESSIONAL", "c1");

        assertThatThrownBy(() -> service.overview(MAR_1, MAR_31, null, null)).hasMessageContaining("vinculado");
        verifyNoInteractions(repository);
    }

    @Test
    void aCompanyAdminIsKeptInTheirCompany() {

        service.overview(MAR_1, MAR_31, "c2", null);
        verify(repository).findRows("c1", null, MAR_1.atStartOfDay(), LocalDate.of(2026, 4, 1).atStartOfDay());

        assertThatThrownBy(() -> service.overview(MAR_1, MAR_31, null, "from-another-company")).hasMessageContaining("Profissional");
    }

    @Test
    void theMasterAdminMustPickACompany() {

        authenticate("MASTER_ADMIN", null);

        assertThatThrownBy(() -> service.overview(MAR_1, MAR_31, null, null)).hasMessageContaining("empresa");

        service.overview(MAR_1, MAR_31, "c2", null);
        verify(repository).findRows("c2", null, MAR_1.atStartOfDay(), LocalDate.of(2026, 4, 1).atStartOfDay());
    }

    @Test
    void clientsAndInvalidPeriodsAreRefused() {

        assertThatThrownBy(() -> service.overview(MAR_31, MAR_1, null, null)).hasMessageContaining("data final");
        assertThatThrownBy(() -> service.overview(MAR_1, MAR_1.plusDays(366), null, null)).hasMessageContaining("um ano");

        authenticate("CLIENT", null);
        assertThatThrownBy(() -> service.overview(MAR_1, MAR_31, "c1", null)).hasMessageContaining("permissão");
        verify(repository, org.mockito.Mockito.never()).findRows(any(), any(), any(), any());
    }

}
