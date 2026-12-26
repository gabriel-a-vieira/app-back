package com.softix.app_back.appointment;

import com.softix.app_back.calendar.AppointmentCalendarEvents;
import com.softix.app_back.client.Client;
import com.softix.app_back.company.Company;
import com.softix.app_back.company.CompanyRepository;
import com.softix.app_back.config.JWTUserData;
import com.softix.app_back.notification.NotificationAudience;
import com.softix.app_back.notification.NotificationEvent;
import com.softix.app_back.notification.NotificationEventType;
import com.softix.app_back.notification.NotificationService;
import com.softix.app_back.professional.Professional;
import com.softix.app_back.service_offering.ServiceOffering;
import com.softix.app_back.user.User;
import com.softix.app_back.user.UserRepository;
import com.softix.app_back.user.UserRole;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import utils.security.SecurityUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Decides who hears about an appointment change: the client, the professional
 * and the company's admins. Staff members are not told about what they did
 * themselves. Best-effort: whoever has no linked user or e-mail is skipped.
 */
@Component
@RequiredArgsConstructor
class AppointmentNotifier {

    private static final List<AppointmentStatus> ACTIVE_STATUSES = List.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED);

    private final UserRepository userRepository;

    private final CompanyRepository companyRepository;

    private final AppointmentServiceItemRepository appointmentServiceItemRepository;

    private final NotificationService notificationService;

    void created(Appointment appointment, List<ServiceOffering> services) {

        NotificationEvent event = baseEvent(appointment, services, NotificationEventType.APPOINTMENT_CREATED, null);

        notifyClient(appointment, event);
        notifyStaff(appointment, event, appointment.getProfessional(), true);

    }

    void cancelled(Appointment appointment) {
        cancelled(appointment, null, appointment.getProfessional());
    }

    void updated(Appointment appointment, List<ServiceOffering> services, LocalDateTime previousStartAt, Professional previousProfessional, AppointmentStatus previousStatus) {

        if (appointment.getStatus() == AppointmentStatus.CANCELLED && previousStatus != AppointmentStatus.CANCELLED) {
            cancelled(appointment, services, previousProfessional);
            return;
        }

        if (previousStatus == AppointmentStatus.CANCELLED && ACTIVE_STATUSES.contains(appointment.getStatus())) {
            created(appointment, services);
            return;
        }

        boolean timeChanged = !appointment.getStartAt().equals(previousStartAt);
        boolean professionalChanged = ACTIVE_STATUSES.contains(appointment.getStatus())
                && previousProfessional != null
                && !Objects.equals(previousProfessional.getId(), appointment.getProfessional().getId());

        NotificationEvent rescheduled = baseEvent(appointment, services, NotificationEventType.APPOINTMENT_RESCHEDULED, previousStartAt);

        if (timeChanged) {
            notifyClient(appointment, rescheduled);
        }

        if (professionalChanged) {

            if (ACTIVE_STATUSES.contains(previousStatus)) {

                // The previous professional knows this appointment by its old time
                notifyStaff(appointment, rescheduled.toBuilder()
                        .type(NotificationEventType.APPOINTMENT_REASSIGNED)
                        .appointmentStartAt(previousStartAt)
                        .appointmentEndAt(null)
                        .build(), previousProfessional, false);
            }

            notifyStaff(appointment, rescheduled.toBuilder()
                    .type(NotificationEventType.APPOINTMENT_CREATED)
                    .previousStartAt(null)
                    .build(), appointment.getProfessional(), false);

            if (timeChanged) {
                notifyStaff(appointment, rescheduled, null, true);
            }

        } else if (timeChanged) {
            notifyStaff(appointment, rescheduled, appointment.getProfessional(), true);
        }

    }

    private void cancelled(Appointment appointment, List<ServiceOffering> services, Professional professional) {

        NotificationEvent event = baseEvent(appointment, services, NotificationEventType.APPOINTMENT_CANCELLED, null);

        notifyClient(appointment, event);
        notifyStaff(appointment, event, professional, true);

    }

    private void notifyClient(Appointment appointment, NotificationEvent event) {

        Client client = appointment.getClient();
        User user = client != null ? findUser(client.getUserId()) : null;

        if (!hasEmail(user)) {
            return;
        }

        send(appointment, event.toBuilder()
                .audience(NotificationAudience.CLIENT)
                .recipientEmail(user.getEmail())
                .recipientName(StringUtils.defaultIfBlank(personName(client), user.getName()))
                .build());

    }

    private void notifyStaff(Appointment appointment, NotificationEvent event, Professional professional, boolean includeAdmins) {

        // By e-mail, professional first: an admin who also attends gets a single message
        Map<String, NotificationEvent> events = new LinkedHashMap<>();

        if (professional != null) {
            addStaff(events, event, findUser(professional.getUserId()), NotificationAudience.PROFESSIONAL);
        }

        if (includeAdmins) {
            userRepository.findByCompanyIdAndRole(appointment.getCompanyId(), UserRole.COMPANY_ADMIN)
                    .forEach(admin -> addStaff(events, event, admin, NotificationAudience.COMPANY_ADMIN));
        }

        events.values().forEach(staffEvent -> send(appointment, staffEvent));

    }

    private void addStaff(Map<String, NotificationEvent> events, NotificationEvent event, User user, NotificationAudience audience) {

        if (!hasEmail(user) || user.getId().equals(currentUserId())) {
            return;
        }

        events.putIfAbsent(user.getEmail().toLowerCase(), event.toBuilder()
                .audience(audience)
                .recipientEmail(user.getEmail())
                .recipientName(user.getName())
                .build());

    }

    private NotificationEvent baseEvent(Appointment appointment, List<ServiceOffering> services, NotificationEventType type, LocalDateTime previousStartAt) {

        Company company = companyRepository.findById(appointment.getCompanyId()).orElse(null);
        Client client = appointment.getClient();

        return NotificationEvent.builder()
                .type(type)
                .appointmentId(appointment.getId())
                .companyName(companyName(company))
                .companyAddress(AppointmentCalendarEvents.formatAddress(company != null ? company.getAddress() : null))
                .professionalName(professionalName(appointment))
                .serviceNames(serviceNames(appointment, services))
                .clientName(personName(client))
                .clientNotes(appointment.getNotes())
                .clientPrefersSilence(Boolean.TRUE.equals(appointment.getPrefersSilence()))
                .changedByClient(client != null && client.getUserId() != null && client.getUserId().equals(currentUserId()))
                .appointmentStartAt(appointment.getStartAt())
                .appointmentEndAt(appointment.getEndAt())
                .previousStartAt(previousStartAt)
                .build();

    }

    /**
     * Deferred until the transaction commits: sending is async, so firing it
     * mid-transaction could announce a change that ends up rolled back.
     */
    private void send(Appointment appointment, NotificationEvent event) {

        // @Version is only bumped at flush, so it's read when sending, after commit,
        // to get the value the calendar invite SEQUENCE needs
        Runnable send = () -> notificationService.notify(event.toBuilder().appointmentVersion(appointment.getVersion()).build());

        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            send.run();
            return;
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                send.run();
            }
        });

    }

    private String serviceNames(Appointment appointment, List<ServiceOffering> services) {

        List<ServiceOffering> resolved = services != null ? services
                : appointmentServiceItemRepository.findByAppointmentIdOrderByExecutionOrderAsc(appointment.getId()).stream()
                .map(AppointmentServiceItem::getServiceOffering)
                .filter(Objects::nonNull)
                .toList();

        return resolved.stream().map(ServiceOffering::getName).filter(StringUtils::isNotBlank).collect(Collectors.joining(", "));

    }

    private User findUser(String userId) {
        return StringUtils.isBlank(userId) ? null : userRepository.findById(userId).orElse(null);
    }

    private static boolean hasEmail(User user) {
        return user != null && StringUtils.isNotBlank(user.getEmail());
    }

    private static String currentUserId() {
        JWTUserData user = SecurityUtils.currentUser();
        return user != null ? user.userId() : null;
    }

    private static String personName(Client client) {
        return client != null && client.getPerson() != null ? client.getPerson().getName() : null;
    }

    static String professionalName(Appointment appointment) {

        return appointment.getProfessional() != null && appointment.getProfessional().getPerson() != null
                ? appointment.getProfessional().getPerson().getName()
                : "";

    }

    static String companyName(Company company) {
        return company == null ? "" : StringUtils.defaultIfBlank(company.getTradeName(), company.getLegalName());
    }

}
