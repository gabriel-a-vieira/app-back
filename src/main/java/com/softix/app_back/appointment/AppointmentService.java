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
import com.softix.app_back.professional.Professional;
import com.softix.app_back.professional.ProfessionalRepository;
import com.softix.app_back.schedule_block.ScheduleBlock;
import com.softix.app_back.schedule_block.ScheduleBlockRepository;
import com.softix.app_back.service_offering.ServiceOffering;
import com.softix.app_back.service_offering.ServiceOfferingRepository;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.softix.app_back.shared.exception.BusinessException;
import com.softix.app_back.shared.time.BusinessClock;
import com.softix.app_back.config.JWTUserData;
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

    /** How an appointment that took place can end. */
    private static final List<AppointmentStatus> OUTCOME_STATUSES = List.of(AppointmentStatus.COMPLETED, AppointmentStatus.NO_SHOW);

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

    private final AppointmentNotifier appointmentNotifier;

    private final CalendarInviteBuilder calendarInviteBuilder;

    private final BusinessClock businessClock;

    @Transactional(readOnly = true)
    public Page<AppointmentDTO> findAll(String search, String status, String clientId, String professionalId, LocalDate dateFrom, LocalDate dateTo, String companyId, Pageable pageable) {

        String resolvedCompanyId = SecurityUtils.resolveCompanyId(companyId);

        AppointmentStatus parsedStatus = parseStatus(status);

        LocalDateTime dateFromTime = dateFrom != null ? dateFrom.atStartOfDay() : LocalDateTime.now();

        LocalDateTime dateToTime = dateTo != null ? dateTo.plusDays(1).atStartOfDay() : LocalDateTime.now().plusDays(7);

        return appointmentRepository.findAdvanced(resolvedCompanyId, search, parsedStatus, clientId, professionalId, dateFromTime, dateToTime, pageable).map(appointmentMapper::toDTO);

    }

    @Transactional(readOnly = true)
    public Page<AppointmentDTO> findAwaitingOutcome(String search, String companyId, Pageable pageable) {

        return appointmentRepository.findAwaitingOutcome(SecurityUtils.resolveCompanyId(companyId), search, BLOCKING_STATUSES, businessClock.now(), pageable)
                .map(appointmentMapper::toDTO);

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

        appointmentNotifier.created(appointment, services);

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
        Professional previousProfessional = appointment.getProfessional();

        Map<String, AppointmentServiceItem> previousItems = appointmentServiceItemRepository.findByAppointmentIdOrderByExecutionOrderAsc(id).stream()
                .collect(Collectors.toMap(AppointmentServiceItem::getServiceOfferingId, Function.identity(), (first, second) -> first));

        List<AppointmentServiceItem> items = buildServiceItems(appointment, services, companyId, previousItems);

        LocalDateTime startAt = dto.getStartAt();
        LocalDateTime endAt = calculateEndAt(startAt, items.stream().mapToInt(AppointmentServiceItem::getDurationMinutes).sum());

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

        if (OUTCOME_STATUSES.contains(newStatus) && newStatus != previousStatus) {
            validateStarted(startAt);
        }

        appointment.setClient(client);
        appointment.setProfessional(professional);
        appointment.setStartAt(startAt);
        appointment.setEndAt(endAt);

        if (newStatus == AppointmentStatus.CANCELLED) {
            appointment.cancel(CancelledBy.COMPANY, currentUserId(), businessClock.now());
        } else {
            appointment.changeStatus(newStatus);
        }

        appointmentRepository.save(appointment);

        appointmentServiceItemRepository.deleteByAppointmentId(id);

        appointmentServiceItemRepository.saveAll(items);

        appointmentNotifier.updated(appointment, services, previousStartAt, previousProfessional, previousStatus);

        return appointmentMapper.toDTO(appointment);

    }

    /** Closes appointments that took place, or corrects how they were closed. Nobody is notified. */
    @Transactional
    public void registerOutcome(List<String> ids, AppointmentStatus outcome) {

        if (!OUTCOME_STATUSES.contains(outcome)) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Informe se o agendamento foi concluído ou se o cliente não compareceu");
        }

        List<Appointment> appointments = findAccessible(ids);

        if (appointments.isEmpty()) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "Agendamento nao encontrado");
        }

        for (Appointment appointment : appointments) {

            if (appointment.getStatus() == AppointmentStatus.CANCELLED) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "Agendamento cancelado não pode ser concluído nem marcado como falta");
            }

            validateStarted(appointment.getStartAt());

            appointment.changeStatus(outcome);

        }

        appointmentRepository.saveAll(appointments);

    }

    private List<Appointment> findAccessible(List<String> ids) {

        String companyId = SecurityUtils.resolveCompanyId(null);

        return companyId == null || companyId.isBlank()
                ? appointmentRepository.findByIdIn(ids)
                : appointmentRepository.findByIdInAndCompanyId(ids, companyId);

    }

    private void validateStarted(LocalDateTime startAt) {

        if (startAt.isAfter(businessClock.now())) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "O agendamento ainda não começou");
        }

    }

    private static String currentUserId() {
        JWTUserData user = SecurityUtils.currentUser();
        return user != null ? user.userId() : null;
    }

    @Transactional
    public void cancelMany(List<String> ids) {

        if (ids == null || ids.isEmpty()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Nenhum agendamento informado");
        }

        List<Appointment> appointments = findAccessible(ids);
        List<Appointment> toNotify = new ArrayList<>();

        for (Appointment appointment : appointments) {

            if (appointment.getStatus() == AppointmentStatus.COMPLETED) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "Agendamento concluido nao pode ser cancelado");
            }

            if (appointment.getStatus() != AppointmentStatus.CANCELLED) {
                toNotify.add(appointment);
            }

            appointment.cancel(CancelledBy.COMPANY, currentUserId(), businessClock.now());

        }

        appointmentRepository.saveAll(appointments);

        for (Appointment appointment : toNotify) {
            appointmentNotifier.cancelled(appointment);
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
        appointmentServiceItemRepository.saveAll(buildServiceItems(appointment, services, companyId, Map.of()));
    }

    /**
     * Services already in the appointment keep the price and duration they were
     * booked with, so a later price change never rewrites past revenue.
     */
    private List<AppointmentServiceItem> buildServiceItems(Appointment appointment, List<ServiceOffering> services, String companyId, Map<String, AppointmentServiceItem> previousItems) {

        List<AppointmentServiceItem> items = new ArrayList<>();

        int order = 1;

        for (ServiceOffering service : services) {

            AppointmentServiceItem previous = previousItems.get(service.getId());
            AppointmentServiceItem item = new AppointmentServiceItem();

            item.setCompanyId(companyId);
            item.setAppointment(appointment);
            item.setServiceOffering(service);
            item.setDurationMinutes(previous != null && previous.getDurationMinutes() != null ? previous.getDurationMinutes() : service.getDurationMinutes());
            item.setPrice(previous != null && previous.getPrice() != null ? previous.getPrice() : service.getPrice());
            item.setExecutionOrder(order++);
            items.add(item);

        }

        return items;

    }

    private LocalDateTime calculateEndAt(LocalDateTime startAt, List<ServiceOffering> services) {
        return calculateEndAt(startAt, calculateTotalMinutes(services));
    }

    private LocalDateTime calculateEndAt(LocalDateTime startAt, int totalMinutes) {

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

        appointmentNotifier.created(appointment, services);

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

        if (appointment.getStatus() == AppointmentStatus.NO_SHOW) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Este agendamento já foi encerrado e não pode ser cancelado");
        }

        if (appointment.getStatus() == AppointmentStatus.CANCELLED) {
            return;
        }

        appointment.cancel(CancelledBy.CLIENT, userId, businessClock.now());

        appointmentRepository.save(appointment);

        appointmentNotifier.cancelled(appointment);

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
                AppointmentNotifier.companyName(company),
                AppointmentNotifier.professionalName(appointment),
                serviceNames,
                AppointmentCalendarEvents.formatAddress(company != null ? company.getAddress() : null),
                false);

        return new CustomerAppointmentCalendarDTO(
                calendarInviteBuilder.buildGoogleCalendarUrl(event),
                calendarInviteBuilder.buildFile(event),
                "agendamento.ics");

    }

}
