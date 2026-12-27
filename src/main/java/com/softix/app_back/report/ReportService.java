package com.softix.app_back.report;

import com.softix.app_back.appointment.AppointmentStatus;
import com.softix.app_back.appointment.CancelledBy;
import com.softix.app_back.config.JWTUserData;
import com.softix.app_back.professional.Professional;
import com.softix.app_back.professional.ProfessionalRepository;
import com.softix.app_back.report.ReportOverviewDTO.*;
import com.softix.app_back.shared.exception.BusinessException;
import com.softix.app_back.shared.time.BusinessClock;
import com.softix.app_back.user.UserRole;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import utils.security.SecurityUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ReportService {

    private static final int MAX_DAYS = 366;

    /** Beyond this the daily bars are too thin to read. */
    private static final int MAX_DAILY_POINTS = 31;

    private static final int MAX_CLIENTS = 10;

    private final ReportRepository reportRepository;

    private final ProfessionalRepository professionalRepository;

    private final BusinessClock businessClock;

    /** The rows of one appointment, summed up. */
    private record Booking(ReportRow info, BigDecimal total) {

        boolean is(AppointmentStatus status) {
            return info.status() == status;
        }

        boolean isOpen() {
            return is(AppointmentStatus.SCHEDULED) || is(AppointmentStatus.CONFIRMED);
        }

    }

    private record Scope(String companyId, String professionalId) {
    }

    @Transactional(readOnly = true)
    public ReportOverviewDTO overview(LocalDate dateFrom, LocalDate dateTo, String companyId, String professionalId) {

        if (dateTo.isBefore(dateFrom)) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "A data final deve ser igual ou posterior à data inicial");
        }

        if (ChronoUnit.DAYS.between(dateFrom, dateTo) >= MAX_DAYS) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Escolha um período de até um ano");
        }

        Scope scope = resolveScope(companyId, professionalId);

        List<ReportRow> rows = findRows(scope, dateFrom, dateTo);
        List<Booking> bookings = toBookings(rows);

        return new ReportOverviewDTO(dateFrom, dateTo,
                revenue(bookings, scope, dateFrom, dateTo),
                professionals(bookings),
                services(rows),
                losses(bookings));

    }

    /** MASTER_ADMIN picks the company, COMPANY_ADMIN gets the whole own company, PROFESSIONAL only the own appointments. */
    private Scope resolveScope(String companyId, String professionalId) {

        JWTUserData user = SecurityUtils.currentUser();
        String role = user != null ? user.role() : null;

        if (UserRole.PROFESSIONAL.name().equals(role) && StringUtils.isNotBlank(user.companyId())) {

            Professional own = professionalRepository.findByCompanyIdAndUserId(user.companyId(), user.userId())
                    .orElseThrow(() -> new BusinessException(HttpStatus.FORBIDDEN, "Seu usuário não está vinculado a um profissional. Peça ao administrador da empresa para fazer o vínculo."));

            return new Scope(user.companyId(), own.getId());

        }

        String resolvedCompanyId;

        if (UserRole.MASTER_ADMIN.name().equals(role)) {
            resolvedCompanyId = companyId;
        } else if (UserRole.COMPANY_ADMIN.name().equals(role)) {
            resolvedCompanyId = user.companyId();
        } else {
            throw new BusinessException(HttpStatus.FORBIDDEN, "Você não tem permissão para ver os relatórios");
        }

        if (StringUtils.isBlank(resolvedCompanyId)) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Selecione uma empresa");
        }

        if (StringUtils.isBlank(professionalId)) {
            return new Scope(resolvedCompanyId, null);
        }

        if (!professionalRepository.existsByIdAndCompanyId(professionalId, resolvedCompanyId)) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Profissional não encontrado");
        }

        return new Scope(resolvedCompanyId, professionalId);

    }

    private List<ReportRow> findRows(Scope scope, LocalDate dateFrom, LocalDate dateTo) {
        return reportRepository.findRows(scope.companyId(), scope.professionalId(), dateFrom.atStartOfDay(), dateTo.plusDays(1).atStartOfDay());
    }

    private static List<Booking> toBookings(List<ReportRow> rows) {
        return group(rows, ReportRow::appointmentId).stream()
                .map(items -> new Booking(items.get(0), sum(items, ReportService::price)))
                .toList();
    }

    private Revenue revenue(List<Booking> bookings, Scope scope, LocalDate dateFrom, LocalDate dateTo) {

        LocalDateTime now = businessClock.now();
        List<Booking> completed = withStatus(bookings, AppointmentStatus.COMPLETED);
        List<Booking> open = bookings.stream().filter(Booking::isOpen).toList();
        BigDecimal realized = sum(completed, Booking::total);
        boolean monthly = ChronoUnit.DAYS.between(dateFrom, dateTo) >= MAX_DAILY_POINTS;

        return new Revenue(realized,
                sum(open, Booking::total),
                completed.size(),
                open.size(),
                open.stream().filter(booking -> !booking.info().startAt().isAfter(now)).count(),
                average(realized, completed.size()),
                previousPeriod(scope, dateFrom, dateTo, now.toLocalDate()),
                monthly,
                series(completed, open, dateFrom, dateTo, monthly));

    }

    private PreviousPeriod previousPeriod(Scope scope, LocalDate dateFrom, LocalDate dateTo, LocalDate today) {

        if (dateFrom.isAfter(today)) {
            return null;
        }

        boolean wholeMonths = dateFrom.getDayOfMonth() == 1 && dateTo.equals(YearMonth.from(dateTo).atEndOfMonth());

        LocalDate previousFrom = wholeMonths
                ? dateFrom.minusMonths(ChronoUnit.MONTHS.between(YearMonth.from(dateFrom), YearMonth.from(dateTo)) + 1)
                : dateFrom.minusDays(ChronoUnit.DAYS.between(dateFrom, dateTo) + 1);

        LocalDate previousTo = dateFrom.minusDays(1);

        // Still running: comparing it with a whole period would always look like a drop
        if (dateTo.isAfter(today)) {
            LocalDate samePoint = previousFrom.plusDays(ChronoUnit.DAYS.between(dateFrom, today));
            previousTo = samePoint.isBefore(previousTo) ? samePoint : previousTo;
        }

        List<Booking> completed = withStatus(toBookings(findRows(scope, previousFrom, previousTo)), AppointmentStatus.COMPLETED);

        return new PreviousPeriod(previousFrom, previousTo, sum(completed, Booking::total));

    }

    private static List<RevenuePoint> series(List<Booking> completed, List<Booking> open, LocalDate dateFrom, LocalDate dateTo, boolean monthly) {

        Function<LocalDate, LocalDate> bucket = date -> monthly ? date.withDayOfMonth(1) : date;
        Function<Booking, LocalDate> bucketOf = booking -> bucket.apply(booking.info().startAt().toLocalDate());

        Map<LocalDate, List<Booking>> completedByDate = completed.stream().collect(Collectors.groupingBy(bucketOf));
        Map<LocalDate, List<Booking>> openByDate = open.stream().collect(Collectors.groupingBy(bucketOf));

        List<RevenuePoint> points = new ArrayList<>();

        for (LocalDate date = bucket.apply(dateFrom); !date.isAfter(dateTo); date = monthly ? date.plusMonths(1) : date.plusDays(1)) {
            points.add(new RevenuePoint(date,
                    sum(completedByDate.getOrDefault(date, List.of()), Booking::total),
                    sum(openByDate.getOrDefault(date, List.of()), Booking::total)));
        }

        return points;

    }

    private static List<ProfessionalPerformance> professionals(List<Booking> bookings) {

        return group(bookings, booking -> booking.info().professionalId()).stream()
                .map(group -> {

                    ReportRow info = group.get(0).info();
                    List<Booking> completed = withStatus(group, AppointmentStatus.COMPLETED);
                    BigDecimal realized = sum(completed, Booking::total);

                    return new ProfessionalPerformance(info.professionalId(), info.professionalName(), completed.size(), realized,
                            average(realized, completed.size()), withStatus(group, AppointmentStatus.NO_SHOW).size());

                })
                .filter(professional -> professional.completedCount() > 0 || professional.noShowCount() > 0)
                .sorted(Comparator.comparing(ProfessionalPerformance::realized).thenComparing(ProfessionalPerformance::completedCount).reversed())
                .toList();

    }

    private static List<ServiceSales> services(List<ReportRow> rows) {

        List<ReportRow> sold = rows.stream()
                .filter(row -> row.status() == AppointmentStatus.COMPLETED && row.serviceId() != null)
                .toList();

        return group(sold, ReportRow::serviceId).stream()
                .map(group -> new ServiceSales(group.get(0).serviceId(), group.get(0).serviceName(), group.size(), sum(group, ReportService::price)))
                .sorted(Comparator.comparing(ServiceSales::quantity).thenComparing(ServiceSales::realized).reversed())
                .toList();

    }

    private static Losses losses(List<Booking> bookings) {

        List<Booking> noShows = withStatus(bookings, AppointmentStatus.NO_SHOW);
        List<Booking> cancelled = withStatus(bookings, AppointmentStatus.CANCELLED);
        int completedCount = withStatus(bookings, AppointmentStatus.COMPLETED).size();

        List<ClientNoShows> clients = group(noShows.stream().filter(booking -> booking.info().clientId() != null).toList(), booking -> booking.info().clientId()).stream()
                .map(group -> new ClientNoShows(group.get(0).info().clientId(), group.get(0).info().clientName(), group.size(), sum(group, Booking::total)))
                .sorted(Comparator.comparing(ClientNoShows::noShowCount).thenComparing(ClientNoShows::amount).reversed())
                .limit(MAX_CLIENTS)
                .toList();

        return new Losses(noShows.size(),
                rate(noShows.size(), completedCount + noShows.size()),
                sum(noShows, Booking::total),
                cancelled.size(),
                rate(cancelled.size(), bookings.size()),
                sum(cancelled, Booking::total),
                countCancelledBy(cancelled, CancelledBy.CLIENT),
                countCancelledBy(cancelled, CancelledBy.COMPANY),
                countCancelledBy(cancelled, null),
                clients);

    }

    private static long countCancelledBy(List<Booking> cancelled, CancelledBy cancelledBy) {
        return cancelled.stream().filter(booking -> booking.info().cancelledBy() == cancelledBy).count();
    }

    private static List<Booking> withStatus(List<Booking> bookings, AppointmentStatus status) {
        return bookings.stream().filter(booking -> booking.is(status)).toList();
    }

    /** Unlike Collectors.groupingBy, accepts a null key (an appointment without professional). */
    private static <T> Collection<List<T>> group(List<T> items, Function<T, String> key) {

        Map<String, List<T>> groups = new LinkedHashMap<>();

        for (T item : items) {
            groups.computeIfAbsent(Objects.requireNonNullElse(key.apply(item), ""), ignored -> new ArrayList<>()).add(item);
        }

        return groups.values();

    }

    private static BigDecimal price(ReportRow row) {
        return row.price() != null ? BigDecimal.valueOf(row.price()) : BigDecimal.ZERO;
    }

    private static <T> BigDecimal sum(Collection<T> items, Function<T, BigDecimal> value) {
        return items.stream().map(value).reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal average(BigDecimal total, int count) {
        return count == 0 ? BigDecimal.ZERO.setScale(2) : total.divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
    }

    private static double rate(int part, int total) {
        return total == 0 ? 0 : (double) part / total;
    }

}
