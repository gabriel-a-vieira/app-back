package com.softix.app_back.report;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record ReportOverviewDTO(LocalDate dateFrom,
                                LocalDate dateTo,
                                Revenue revenue,
                                List<ProfessionalPerformance> professionals,
                                List<ServiceSales> services,
                                Losses losses) {

    /**
     * Realized = completed appointments; expected = scheduled or confirmed ones.
     * The previous period is null when the selected one has not started yet.
     */
    public record Revenue(BigDecimal realized,
                          BigDecimal expected,
                          long completedCount,
                          long openCount,
                          long awaitingOutcomeCount,
                          BigDecimal averageTicket,
                          PreviousPeriod previous,
                          boolean monthly,
                          List<RevenuePoint> series) {
    }

    /** What had been realized up to the same point of the period before. */
    public record PreviousPeriod(LocalDate dateFrom, LocalDate dateTo, BigDecimal realized) {
    }

    /** A day, or a month (its first day) when the series is monthly. */
    public record RevenuePoint(LocalDate date, BigDecimal realized, BigDecimal expected) {
    }

    public record ProfessionalPerformance(String id, String name, long completedCount, BigDecimal realized, BigDecimal averageTicket, long noShowCount) {
    }

    /** Completed appointments only. */
    public record ServiceSales(String id, String name, long quantity, BigDecimal realized) {
    }

    /** Rates go from 0 to 1. No-shows are measured over completed + no-shows; cancellations over everything booked. */
    public record Losses(long noShowCount,
                         double noShowRate,
                         BigDecimal noShowAmount,
                         long cancelledCount,
                         double cancellationRate,
                         BigDecimal cancelledAmount,
                         long cancelledByClient,
                         long cancelledByCompany,
                         long cancelledByUnknown,
                         List<ClientNoShows> clients) {
    }

    public record ClientNoShows(String id, String name, long noShowCount, BigDecimal amount) {
    }

}
