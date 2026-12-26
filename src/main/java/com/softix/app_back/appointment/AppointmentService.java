package com.softix.app_back.appointment;

import lombok.RequiredArgsConstructor;
import com.softix.app_back.appointment.customer_appointment.CustomerAppointmentDTO;
import com.softix.app_back.appointment.customer_appointment.CustomerAppointmentRequest;
import com.softix.app_back.availability.Availability;
import com.softix.app_back.appointment.customer_appointment.CustomerAppointmentCalendarDTO;
import com.softix.app_back.availability.AvailabilityRepository;
import com.softix.app_back.calendar.AppointmentCalendarEvents;
import com.softix.app_back.calendar.CalendarEvent;
import com.softix.app_back.calendar.CalendarInviteBuilder;
import com.softix.app_back.client.Client;
import com.softix.app_back.company.Company;
import com.softix.app_back.company.CompanyRepository;
import com.softix.app_back.client.ClientRepository;
import com.softix.app_back.client.ClientService;
import com.softix.app_back.notification.NotificationEvent;
import com.softix.app_back.notification.NotificationEventType;
import com.softix.app_back.notification.NotificationService;
import com.softix.app_back.professional.Professional;
import com.softix.app_back.professional.ProfessionalRepository;
import com.softix.app_back.schedule_block.ScheduleBlock;
import com.softix.app_back.schedule_block.ScheduleBlockRepository;
import com.softix.app_back.service_offering.ServiceOffering;
import com.softix.app_back.service_offering.ServiceOfferingRepository;
import com.softix.app_back.user.User;
import com.softix.app_back.user.UserRepository;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.softix.app_back.shared.exception.BusinessException;
import utils.security.SecurityUtils;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AppointmentService {

    private static final List<AppointmentStatus> BLOCKING_STATUSES = List.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED);

    private static final int SLOT_INTERVAL_MINUTES = 15;

    private final AppointmentRepository appointmentRepository;

    private final AppointmentServiceItemRepository appointmentServiceItemRepository;

    private final ClientRepository clientRepository;

    private final ProfessionalRepository professionalRepository;

    private final ServiceOfferingRepository serviceOfferingRepository;

    private final AvailabilityRepository availabilityRepository;

    private final ScheduleBlockRepository scheduleBlockRepository;

    private final CompanyRepository companyRepository;

    private final ClientService clientService;

    private final AppointmentMapper appointmentMapper;

    private final UserRepository userRepository;

    private final NotificationService notificationService;

    private final CalendarInviteBuilder calendarInviteBuilder;

    @Transactional(readOnly = true)
    public Page<AppointmentDTO> findAll(String search, String status, String clientId, String professionalId, LocalDate dateFrom, LocalDate dateTo, String companyId, Pageable pageable) {

        String resolvedCompanyId = SecurityUtils.resolveCompanyId(companyId);

        AppointmentStatus parsedStatus = parseStatus(status);

        LocalDateTime dateFromTime = dateFrom != null ? dateFrom.atStartOfDay() : LocalDateTime.now();

        LocalDateTime dateToTime = dateTo != null ? dateTo.plusDays(1).atStartOfDay() : LocalDateTime.now().plusDays(7);

        return appointmentRepository.findAdvanced(resolvedCompanyId, search, parsedStatus, clientId, professionalId, dateFromTime, dateToTime, pageable).map(appointmentMapper::toDTO);

    }

    @Transactional(readOnly = true)
    public AppointmentDTO findById(String id) {

        String companyId = SecurityUtils.resolveCompanyId(null);
        Appointment appointment = findAppointment(id, companyId);

        return appointmentMapper.toDTO(appointment);

    }

    @Transactional
    public AppointmentDTO save(AppointmentDTO dto) {

        String companyId = SecurityUtils.resolveCompanyId(dto.getCompanyId());
        validateCompanyId(companyId);

        Client client = findClient(dto.getClientId(), companyId);
        Professional professional = findProfessional(dto.getProfessionalId(), companyId);
        List<ServiceOffering> services = findServices(dto.getServiceIds(), companyId);

        LocalDateTime startAt = dto.getStartAt();
        validateStartAt(startAt);

        LocalDateTime endAt = calculateEndAt(startAt, services);

        validateAvailability(professional.getId(), companyId, startAt, endAt);
        validateNotBlocked(professional.getId(), companyId, startAt, endAt);
        validateConflict(professional.getId(), companyId, startAt, endAt, null);

        Appointment appointment = new Appointment();

        appointment.setCompanyId(companyId);
        appointment.setClient(client);
        appointment.setProfessional(professional);
        appointment.setStartAt(startAt);
        appointment.setEndAt(endAt);
        appointment.setStatus(AppointmentStatus.SCHEDULED);

        appointmentRepository.save(appointment);

        saveServiceItems(appointment, services, companyId);

        notifyAppointment(appointment, services, NotificationEventType.APPOINTMENT_CREATED, null);

        return appointmentMapper.toDTO(appointment);

    }

    @Transactional
    public AppointmentDTO update(String id, AppointmentDTO dto) {

        String companyId = SecurityUtils.resolveCompanyId(dto.getCompanyId());

        validateCompanyId(companyId);

        Appointment appointment = findAppointment(id, companyId);
        Client client = findClient(dto.getClientId(), companyId);
        Professional professional = findProfessional(dto.getProfessionalId(), companyId);
        List<ServiceOffering> services = findServices(dto.getServiceIds(), companyId);

        LocalDateTime previousStartAt = appointment.getStartAt();
        AppointmentStatus previousStatus = appointment.getStatus();

        LocalDateTime startAt = dto.getStartAt();
        LocalDateTime endAt = calculateEndAt(startAt, services);

        AppointmentStatus newStatus = dto.getStatus() != null ? dto.getStatus() : appointment.getStatus();

        if (BLOCKING_STATUSES.contains(newStatus)) {

            validateAvailability(professional.getId(), companyId, startAt, endAt);
            validateConflict(professional.getId(), companyId, startAt, endAt, id);

            // An appointment booked before the block was created is kept, so it can still be
            // confirmed or have its services edited in place; only taking up new time is refused
            if (!BLOCKING_STATUSES.contains(previousStatus) || !fitsInCurrentPeriod(appointment, professional, startAt, endAt)) {
                validateNotBlocked(professional.getId(), companyId, startAt, endAt);
            }

        }

        appointment.setClient(client);
        appointment.setProfessional(professional);
        appointment.setStartAt(startAt);
        appointment.setEndAt(endAt);
        appointment.setStatus(newStatus);

        appointmentRepository.save(appointment);

        appointmentServiceItemRepository.deleteByAppointmentId(id);

        saveServiceItems(appointment, services, companyId);

        if (newStatus == AppointmentStatus.CANCELLED && previousStatus != AppointmentStatus.CANCELLED) {
            notifyAppointment(appointment, services, NotificationEventType.APPOINTMENT_CANCELLED, null);
        } else if (!startAt.equals(previousStartAt)) {
            notifyAppointment(appointment, services, NotificationEventType.APPOINTMENT_RESCHEDULED, previousStartAt);
        }

        return appointmentMapper.toDTO(appointment);

    }

    @Transactional
    public void cancelMany(List<String> ids) {

        if (ids == null || ids.isEmpty()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Nenhum agendamento informado");
        }

        String companyId = SecurityUtils.resolveCompanyId(null);
        List<Appointment> appointments;

        if (companyId == null || companyId.isBlank()) {
            appointments = appointmentRepository.findByIdIn(ids);
        } else {
            appointments = appointmentRepository.findByIdInAndCompanyId(ids, companyId);
        }

        List<Appointment> toNotify = new ArrayList<>();

        for (Appointment appointment : appointments) {

            if (appointment.getStatus() == AppointmentStatus.COMPLETED) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "Agendamento concluido nao pode ser cancelado");
            }

            if (appointment.getStatus() != AppointmentStatus.CANCELLED) {
                toNotify.add(appointment);
            }

            appointment.setStatus(AppointmentStatus.CANCELLED);

        }

        appointmentRepository.saveAll(appointments);

        for (Appointment appointment : toNotify) {
            notifyAppointment(appointment, null, NotificationEventType.APPOINTMENT_CANCELLED, null);
        }

    }

    @Transactional(readOnly = true)
    public List<String> findAvailableSlots(String professionalId, LocalDate date, List<String> serviceIds, String companyId, String ignoreAppointmentId) {

        companyId = StringUtils.isBlank(companyId) ? SecurityUtils.resolveCompanyId(companyId) : companyId;

        validateCompanyId(companyId);

        Professional professional = findProfessional(professionalId, companyId);
        List<ServiceOffering> services = findServices(serviceIds, companyId);

        int totalMinutes = calculateTotalMinutes(services);
        DayOfWeek day = date.getDayOfWeek();

        List<Availability> availabilities = availabilityRepository.findByProfessionalIdAndDayWeekAndCompanyIdOrderByStartTimeAsc(professional.getId(), day, companyId);

        if (availabilities.isEmpty()) {
            return List.of();
        }

        LocalDateTime dayStart = date.atStartOfDay();
        LocalDateTime dayEnd = date.plusDays(1).atStartOfDay();

        List<Appointment> booked = appointmentRepository.findByCompanyIdAndProfessionalIdAndStatusInAndStartAtLessThanAndEndAtGreaterThan(companyId, professional.getId(), BLOCKING_STATUSES, dayEnd, dayStart);

        if (ignoreAppointmentId != null && !ignoreAppointmentId.isBlank()) {
            booked = booked.stream().filter(appointment -> !ignoreAppointmentId.equals(appointment.getId())).toList();
        }

        List<ScheduleBlock> blocks = scheduleBlockRepository.findOverlapping(companyId, professional.getId(), dayStart, dayEnd);

        List<String> slots = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();

        for (Availability availability : availabilities) {

            LocalDateTime current = LocalDateTime.of(date, availability.getStartTime());
            LocalDateTime availabilityEnd = LocalDateTime.of(date, availability.getEndTime());

            while (!current.plusMinutes(totalMinutes).isAfter(availabilityEnd)) {

                LocalDateTime candidateEnd = current.plusMinutes(totalMinutes);

                boolean past = current.isBefore(now);
                boolean conflict = hasConflict(booked, current, candidateEnd);
                boolean blocked = isBlocked(blocks, current, candidateEnd);

                if (!past && !conflict && !blocked) {
                    slots.add(formatTime(current.toLocalTime()));
                }

                current = current.plusMinutes(SLOT_INTERVAL_MINUTES);

            }

        }

        return slots.stream().distinct().toList();

    }

    private Appointment findAppointment(String id, String companyId) {

        Appointment appointment = appointmentRepository.findById(id).orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "Agendamento nao encontrado"));

        if (companyId != null && !companyId.isBlank() && !companyId.equals(appointment.getCompanyId())) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "Agendamento nao encontrado");
        }

        return appointment;

    }

    private Client findClient(String id, String companyId) {
        return clientRepository.findByIdAndCompanyId(id, companyId).orElseThrow(() -> new BusinessException(HttpStatus.BAD_REQUEST, "Cliente nao encontrado"));
    }

    private Professional findProfessional(String id, String companyId) {
        return professionalRepository.findByIdAndCompanyId(id, companyId).orElseThrow(() -> new BusinessException(HttpStatus.BAD_REQUEST, "Profissional nao encontrado"));
    }

    private List<ServiceOffering> findServices(List<String> ids, String companyId) {

        if (ids == null || ids.isEmpty()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Selecione pelo menos um servico");
        }

        List<String> uniqueIds = ids.stream().filter(Objects::nonNull).distinct().toList();

        List<ServiceOffering> found = serviceOfferingRepository.findByIdInAndCompanyId(uniqueIds, companyId);

        if (found.size() != uniqueIds.size()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Um ou mais servicos nao foram encontrados");
        }

        Map<String, ServiceOffering> byId = found.stream().collect(Collectors.toMap(ServiceOffering::getId, Function.identity()));

        return uniqueIds.stream().map(byId::get).toList();

    }

    private void saveServiceItems(Appointment appointment, List<ServiceOffering> services, String companyId) {

        List<AppointmentServiceItem> items = new ArrayList<>();

        int order = 1;

        for (ServiceOffering service : services) {

            AppointmentServiceItem item = new AppointmentServiceItem();

            item.setCompanyId(companyId);
            item.setAppointment(appointment);
            item.setServiceOffering(service);
            item.setDurationMinutes(service.getDurationMinutes());
            item.setPrice(service.getPrice());
            item.setExecutionOrder(order++);
            items.add(item);

        }

        appointmentServiceItemRepository.saveAll(items);

    }

    private LocalDateTime calculateEndAt(LocalDateTime startAt, List<ServiceOffering> services) {

        int totalMinutes = calculateTotalMinutes(services);

        LocalDateTime endAt = startAt.plusMinutes(totalMinutes);

        if (!startAt.toLocalDate().equals(endAt.toLocalDate())) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "O agendamento nao pode ultrapassar o final do dia");
        }

        return endAt;

    }

    private int calculateTotalMinutes(List<ServiceOffering> services) {
        return services.stream().mapToInt(ServiceOffering::getDurationMinutes).sum();
    }

    private void validateAvailability(String professionalId, String companyId, LocalDateTime startAt, LocalDateTime endAt) {

        DayOfWeek day = startAt.getDayOfWeek();

        List<Availability> availabilities = availabilityRepository.findByProfessionalIdAndDayWeekAndCompanyIdOrderByStartTimeAsc(professionalId, day, companyId);
        LocalTime startTime = startAt.toLocalTime();
        LocalTime endTime = endAt.toLocalTime();

        boolean fits = availabilities.stream().anyMatch(availability -> !startTime.isBefore(availability.getStartTime()) && !endTime.isAfter(availability.getEndTime()));

        if (!fits) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Horario fora da disponibilidade do profissional");
        }

    }

    private void validateConflict(String professionalId, String companyId, LocalDateTime startAt, LocalDateTime endAt, String ignoreId) {

        boolean conflict = appointmentRepository.existsConflict(companyId, professionalId, BLOCKING_STATUSES, startAt, endAt, ignoreId);

        if (conflict) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Este horario ja esta ocupado para o profissional");
        }

    }

    private void validateNotBlocked(String professionalId, String companyId, LocalDateTime startAt, LocalDateTime endAt) {

        if (!scheduleBlockRepository.findOverlapping(companyId, professionalId, startAt, endAt).isEmpty()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Este horário está bloqueado na agenda");
        }

    }

    private boolean fitsInCurrentPeriod(Appointment appointment, Professional professional, LocalDateTime startAt, LocalDateTime endAt) {

        return appointment.getProfessional() != null
                && professional.getId().equals(appointment.getProfessional().getId())
                && !startAt.isBefore(appointment.getStartAt())
                && !endAt.isAfter(appointment.getEndAt());

    }

    private boolean isBlocked(List<ScheduleBlock> blocks, LocalDateTime startAt, LocalDateTime endAt) {
        return blocks.stream().anyMatch(block -> block.getStartAt().isBefore(endAt) && block.getEndAt().isAfter(startAt));
    }

    private boolean hasConflict(List<Appointment> appointments, LocalDateTime startAt, LocalDateTime endAt) {
        return appointments.stream().anyMatch(appointment -> appointment.getStartAt().isBefore(endAt) && appointment.getEndAt().isAfter(startAt));
    }

    private AppointmentStatus parseStatus(String status) {

        if (status == null || status.isBlank() || "ALL".equalsIgnoreCase(status)) {
            return null;
        }

        try {
            return AppointmentStatus.valueOf(status.toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Status invalido");
        }

    }

    private void validateCompanyId(String companyId) {

        if (companyId == null || companyId.isBlank()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Empresa nao informada");
        }

    }

    private void validateStartAt(LocalDateTime startAt) {

        if (startAt == null) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Data e horario sao obrigatorios");
        }

        if (startAt.isBefore(LocalDateTime.now())) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Nao e possivel criar um agendamento no passado");
        }

    }

    private String formatTime(LocalTime time) {
        return String.format("%02d:%02d", time.getHour(), time.getMinute());
    }

    @Transactional
    public CustomerAppointmentDTO saveCustomer(CustomerAppointmentRequest request) {

        Client client = clientService.findOrCreateForCustomer(request.getCompanyId());
        Professional professional = findProfessional(request.getProfessionalId(), request.getCompanyId());
        List<ServiceOffering> services = findServices(request.getServiceIds(), request.getCompanyId());

        LocalDateTime startAt = request.getStartAt();

        if (startAt == null || startAt.isBefore(LocalDateTime.now())) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Horario de agendamento invalido");
        }

        LocalDateTime endAt = calculateEndAt(startAt, services);

        validateAvailability(professional.getId(), request.getCompanyId(), startAt, endAt);
        validateNotBlocked(professional.getId(), request.getCompanyId(), startAt, endAt);
        validateConflict(professional.getId(), request.getCompanyId(), startAt, endAt, null);

        Appointment appointment = new Appointment();
        appointment.setCompanyId(request.getCompanyId());
        appointment.setClient(client);
        appointment.setProfessional(professional);
        appointment.setStartAt(startAt);
        appointment.setEndAt(endAt);
        appointment.setStatus(AppointmentStatus.SCHEDULED);
        appointment.setNotes(StringUtils.trim(request.getNotes()));
        appointment.setPrefersSilence(Boolean.TRUE.equals(request.getPrefersSilence()));

        appointmentRepository.save(appointment);

        saveServiceItems(appointment, services, request.getCompanyId());

        notifyAppointment(appointment, services, NotificationEventType.APPOINTMENT_CREATED, null);

        return appointmentMapper.toCustomerDTO(appointment);

    }

    @Transactional(readOnly = true)
    public Page<CustomerAppointmentDTO> findMine(Pageable pageable) {

        String userId = SecurityUtils.userId();
        return appointmentRepository.findMine(userId, LocalDate.now().atStartOfDay(), pageable).map(appointmentMapper::toCustomerDTO);

    }

    @Transactional(readOnly = true)
    public CustomerAppointmentDTO findMineById(String id) {

        String userId = SecurityUtils.userId();
        Appointment appointment = appointmentRepository.findMineById(id, userId).orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "Agendamento nao encontrado"));
        return appointmentMapper.toCustomerDTO(appointment);

    }

    @Transactional
    public void cancelMine(String id) {

        String userId = SecurityUtils.userId();

        Appointment appointment = appointmentRepository.findMineById(id, userId).orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "Agendamento nao encontrado"));

        if (appointment.getStatus() == AppointmentStatus.COMPLETED) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Agendamento concluido nao pode ser cancelado");
        }

        if (appointment.getStatus() == AppointmentStatus.CANCELLED) {
            return;
        }

        appointment.setStatus(AppointmentStatus.CANCELLED);

        appointmentRepository.save(appointment);

        notifyAppointment(appointment, null, NotificationEventType.APPOINTMENT_CANCELLED, null);

    }

    /**
     * The logged-in client's own appointment as calendar data for the app's
     * "Adicionar ao calendario" button: a Google Calendar link and an .ics file
     * whose UID/SEQUENCE match the e-mailed invites, so a later reschedule or
     * cancel e-mail updates the same entry.
     */
    @Transactional(readOnly = true)
    public CustomerAppointmentCalendarDTO findMineCalendar(String id) {

        String userId = SecurityUtils.userId();

        Appointment appointment = appointmentRepository.findMineById(id, userId).orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "Agendamento nao encontrado"));

        if (appointment.getStatus() == AppointmentStatus.CANCELLED) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Agendamento cancelado nao pode ser adicionado ao calendario");
        }

        Company company = companyRepository.findById(appointment.getCompanyId()).orElse(null);

        String serviceNames = appointmentServiceItemRepository.findByAppointmentIdOrderByExecutionOrderAsc(appointment.getId()).stream()
                .map(item -> item.getServiceOffering() != null ? item.getServiceOffering().getName() : null)
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.joining(", "));

        CalendarEvent event = AppointmentCalendarEvents.of(
                appointment.getId(),
                appointment.getVersion(),
                appointment.getStartAt(),
                appointment.getEndAt(),
                companyName(company),
                professionalName(appointment),
                serviceNames,
                AppointmentCalendarEvents.formatAddress(company != null ? company.getAddress() : null),
                false);

        return new CustomerAppointmentCalendarDTO(
                calendarInviteBuilder.buildGoogleCalendarUrl(event),
                calendarInviteBuilder.buildFile(event),
                "agendamento.ics");

    }

    /**
     * Builds the notification payload and hands it to NotificationService,
     * deferred to run only after this transaction actually commits -- a call
     * fired mid-transaction (NotificationService.notify is async) could
     * otherwise notify for an appointment change that later gets rolled
     * back. Silently skips when the client has no linked User or that user
     * has no email -- notification is best-effort, not a requirement to
     * complete the booking/cancel/reschedule.
     */
    private void notifyAppointment(Appointment appointment, List<ServiceOffering> services, NotificationEventType type, LocalDateTime previousStartAt) {

        Client client = appointment.getClient();

        if (client == null || client.getUserId() == null || client.getUserId().isBlank()) {
            return;
        }

        User user = userRepository.findById(client.getUserId()).orElse(null);

        if (user == null || user.getEmail() == null || user.getEmail().isBlank()) {
            return;
        }

        String recipientName = client.getPerson() != null && StringUtils.isNotBlank(client.getPerson().getName())
                ? client.getPerson().getName()
                : user.getName();

        String serviceNames = services == null ? "" : services.stream().map(ServiceOffering::getName).collect(Collectors.joining(", "));

        Company company = companyRepository.findById(appointment.getCompanyId()).orElse(null);

        NotificationEvent event = NotificationEvent.builder()
                .type(type)
                .recipientEmail(user.getEmail())
                .recipientName(recipientName)
                .appointmentId(appointment.getId())
                .companyName(companyName(company))
                .companyAddress(AppointmentCalendarEvents.formatAddress(company != null ? company.getAddress() : null))
                .professionalName(professionalName(appointment))
                .serviceNames(serviceNames)
                .appointmentStartAt(appointment.getStartAt())
                .appointmentEndAt(appointment.getEndAt())
                .previousStartAt(previousStartAt)
                .build();

        if (TransactionSynchronizationManager.isSynchronizationActive()) {

            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    // @Version is only bumped at flush, so it's read here, after
                    // commit, to get the value the calendar invite SEQUENCE needs
                    notificationService.notify(event.toBuilder().appointmentVersion(appointment.getVersion()).build());
                }
            });

        } else {
            notificationService.notify(event.toBuilder().appointmentVersion(appointment.getVersion()).build());
        }

    }

    private String professionalName(Appointment appointment) {

        return appointment.getProfessional() != null && appointment.getProfessional().getPerson() != null
                ? appointment.getProfessional().getPerson().getName()
                : "";

    }

    private String companyName(Company company) {

        if (company == null) {
            return "";
        }

        return StringUtils.isNotBlank(company.getTradeName()) ? company.getTradeName() : company.getLegalName();

    }

}
