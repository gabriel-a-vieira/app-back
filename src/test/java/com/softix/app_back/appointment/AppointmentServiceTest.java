package com.softix.app_back.appointment;

import com.softix.app_back.appointment.customer_appointment.CustomerAppointmentCalendarDTO;
import com.softix.app_back.appointment.customer_appointment.CustomerAppointmentRequest;
import com.softix.app_back.client.ClientService;
import com.softix.app_back.availability.Availability;
import com.softix.app_back.calendar.CalendarInviteBuilder;
import com.softix.app_back.company.Company;
import com.softix.app_back.availability.AvailabilityRepository;
import com.softix.app_back.client.Client;
import com.softix.app_back.client.ClientRepository;
import com.softix.app_back.company.CompanyRepository;
import com.softix.app_back.notification.NotificationEvent;
import com.softix.app_back.notification.NotificationEventType;
import com.softix.app_back.notification.NotificationService;
import com.softix.app_back.person.Person;
import com.softix.app_back.professional.Professional;
import com.softix.app_back.professional.ProfessionalRepository;
import com.softix.app_back.schedule_block.ScheduleBlock;
import com.softix.app_back.schedule_block.ScheduleBlockRepository;
import com.softix.app_back.service_offering.ServiceOffering;
import com.softix.app_back.service_offering.ServiceOfferingRepository;
import com.softix.app_back.shared.exception.BusinessException;
import com.softix.app_back.shared.time.BusinessClock;
import com.softix.app_back.user.User;
import com.softix.app_back.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import com.softix.app_back.config.JWTUserData;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers AppointmentService's booking invariants: slot computation
 * (findAvailableSlots), the validations that guard save/update (no
 * past-dated bookings, no crossing midnight, must fit the professional's
 * availability, no double-booking), and the company-scoping/status rules
 * in cancelMany. This is exactly the kind of date/time arithmetic and
 * multi-tenant scoping that tends to break silently, and the codebase had
 * little to no test coverage for it.
 */
@ExtendWith(MockitoExtension.class)
class AppointmentServiceTest {

    @Mock
    private ProfessionalRepository professionalRepository;

    @Mock
    private ServiceOfferingRepository serviceOfferingRepository;

    @Mock
    private AvailabilityRepository availabilityRepository;

    @Mock
    private ScheduleBlockRepository scheduleBlockRepository;

    @Mock
    private AppointmentRepository appointmentRepository;

    @Mock
    private ClientRepository clientRepository;

    @Mock
    private AppointmentServiceItemRepository appointmentServiceItemRepository;

    @Mock
    private AppointmentMapper appointmentMapper;

    @Mock
    private ClientService clientService;

    @Mock
    private CompanyRepository companyRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private NotificationService notificationService;

    @Spy
    private CalendarInviteBuilder calendarInviteBuilder = new CalendarInviteBuilder("America/Sao_Paulo");

    @Spy
    private BusinessClock businessClock = new BusinessClock("America/Sao_Paulo");

    @InjectMocks
    private AppointmentService appointmentService;

    private static final String PROFESSIONAL_ID = "prof-1";
    private static final String SERVICE_ID = "svc-1";
    private static final String CLIENT_ID = "client-1";
    private static final String COMPANY_ID = "company-1";
    private static final String OTHER_COMPANY_ID = "company-2";
    private static final String APPOINTMENT_ID = "appt-1";

    @BeforeEach
    void useARealNotifier() {
        ReflectionTestUtils.setField(appointmentService, "appointmentNotifier",
                new AppointmentNotifier(userRepository, companyRepository, appointmentServiceItemRepository, notificationService));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(String role, String companyId) {
        JWTUserData user = JWTUserData.builder().userId("user-1").companyId(companyId).role(role).email("user@softix.com").build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
    }

    /** Builds a valid, in-window request: 30-minute service, 09:00-17:00 availability, no conflicts. */
    private AppointmentDTO buildValidDto(LocalDateTime startAt) {
        Client client = new Client();
        client.setId(CLIENT_ID);
        return buildValidDto(startAt, client);
    }

    /** Same as above, but with a caller-supplied client (e.g. one linked to a User, for notification tests). */
    private AppointmentDTO buildValidDto(LocalDateTime startAt, Client client) {

        Professional professional = new Professional();
        professional.setId(PROFESSIONAL_ID);

        ServiceOffering service = new ServiceOffering();
        service.setId(SERVICE_ID);
        service.setDurationMinutes(30);

        Availability availability = new Availability();
        availability.setProfessionalId(PROFESSIONAL_ID);
        availability.setDayWeek(startAt.getDayOfWeek());
        availability.setStartTime(LocalTime.of(9, 0));
        availability.setEndTime(LocalTime.of(17, 0));

        when(professionalRepository.findByIdAndCompanyId(PROFESSIONAL_ID, COMPANY_ID)).thenReturn(Optional.of(professional));
        when(clientRepository.findByIdAndCompanyId(CLIENT_ID, COMPANY_ID)).thenReturn(Optional.of(client));
        when(serviceOfferingRepository.findByIdInAndCompanyId(List.of(SERVICE_ID), COMPANY_ID)).thenReturn(List.of(service));
        // lenient: not every scenario built from this helper reaches the availability check
        // (e.g. it throws earlier on a past date, or skips it entirely for non-blocking statuses)
        org.mockito.Mockito.lenient().when(availabilityRepository.findByProfessionalIdAndDayWeekAndCompanyIdOrderByStartTimeAsc(PROFESSIONAL_ID, startAt.getDayOfWeek(), COMPANY_ID))
                .thenReturn(List.of(availability));

        AppointmentDTO dto = new AppointmentDTO();
        dto.setCompanyId(COMPANY_ID);
        dto.setClientId(CLIENT_ID);
        dto.setProfessionalId(PROFESSIONAL_ID);
        dto.setServiceIds(List.of(SERVICE_ID));
        dto.setStartAt(startAt);

        return dto;

    }

    @Test
    void save_throwsWhenStartAtIsInThePast() {

        LocalDateTime pastStart = LocalDateTime.now().minusDays(1);
        AppointmentDTO dto = buildValidDto(pastStart);

        assertThatThrownBy(() -> appointmentService.save(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("passado");
    }

    @Test
    void save_throwsWhenAppointmentCrossesMidnight() {

        LocalDate date = LocalDate.now().plusDays(30);
        AppointmentDTO dto = buildValidDto(date.atTime(23, 50));

        assertThatThrownBy(() -> appointmentService.save(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("final do dia");
    }

    @Test
    void save_throwsWhenOutsideProfessionalAvailability() {

        LocalDate date = LocalDate.now().plusDays(30);
        AppointmentDTO dto = buildValidDto(date.atTime(8, 0));

        assertThatThrownBy(() -> appointmentService.save(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("disponibilidade");
    }

    @Test
    void save_throwsWhenConflictingAppointmentExists() {

        LocalDate date = LocalDate.now().plusDays(30);
        AppointmentDTO dto = buildValidDto(date.atTime(10, 0));

        when(appointmentRepository.existsConflict(eq(COMPANY_ID), eq(PROFESSIONAL_ID), any(), any(), any(), any())).thenReturn(true);

        assertThatThrownBy(() -> appointmentService.save(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("ocupado");
    }

    @Test
    void save_persistsScheduledAppointmentWhenValid() {

        LocalDate date = LocalDate.now().plusDays(30);
        LocalDateTime startAt = date.atTime(10, 0);
        AppointmentDTO dto = buildValidDto(startAt);

        when(appointmentRepository.existsConflict(eq(COMPANY_ID), eq(PROFESSIONAL_ID), any(), any(), any(), any())).thenReturn(false);
        when(appointmentMapper.toDTO(any())).thenReturn(new AppointmentDTO());

        appointmentService.save(dto);

        ArgumentCaptor<Appointment> captor = ArgumentCaptor.forClass(Appointment.class);
        verify(appointmentRepository).save(captor.capture());

        Appointment saved = captor.getValue();
        assertThat(saved.getStatus()).isEqualTo(AppointmentStatus.SCHEDULED);
        assertThat(saved.getStartAt()).isEqualTo(startAt);
        assertThat(saved.getEndAt()).isEqualTo(startAt.plusMinutes(30));
        assertThat(saved.getCompanyId()).isEqualTo(COMPANY_ID);

        // The plain client from buildValidDto has no linked User -- nothing to notify.
        verify(notificationService, never()).notify(any());
    }

    @Test
    void save_notifiesTheLinkedUserByEmailWhenAppointmentIsCreated() {

        LocalDate date = LocalDate.now().plusDays(30);
        LocalDateTime startAt = date.atTime(10, 0);

        Person clientPerson = new Person();
        clientPerson.setName("Maria Cliente");

        Client client = new Client();
        client.setId(CLIENT_ID);
        client.setUserId("user-1");
        client.setPerson(clientPerson);

        AppointmentDTO dto = buildValidDto(startAt, client);

        User user = new User();
        user.setId("user-1");
        user.setEmail("maria@teste.com");
        user.setName("Maria Cliente");

        when(userRepository.findById("user-1")).thenReturn(Optional.of(user));
        when(appointmentRepository.existsConflict(eq(COMPANY_ID), eq(PROFESSIONAL_ID), any(), any(), any(), any())).thenReturn(false);
        when(appointmentMapper.toDTO(any())).thenReturn(new AppointmentDTO());

        appointmentService.save(dto);

        ArgumentCaptor<NotificationEvent> captor = ArgumentCaptor.forClass(NotificationEvent.class);
        verify(notificationService).notify(captor.capture());

        NotificationEvent event = captor.getValue();
        assertThat(event.getType()).isEqualTo(NotificationEventType.APPOINTMENT_CREATED);
        assertThat(event.getRecipientEmail()).isEqualTo("maria@teste.com");
        assertThat(event.getRecipientName()).isEqualTo("Maria Cliente");
        assertThat(event.getAppointmentStartAt()).isEqualTo(startAt);
    }

    @Test
    void save_skipsNotificationWhenLinkedUserHasNoEmail() {

        LocalDate date = LocalDate.now().plusDays(30);
        LocalDateTime startAt = date.atTime(10, 0);

        Client client = new Client();
        client.setId(CLIENT_ID);
        client.setUserId("user-1");

        AppointmentDTO dto = buildValidDto(startAt, client);

        User userWithoutEmail = new User();
        userWithoutEmail.setId("user-1");

        when(userRepository.findById("user-1")).thenReturn(Optional.of(userWithoutEmail));
        when(appointmentRepository.existsConflict(eq(COMPANY_ID), eq(PROFESSIONAL_ID), any(), any(), any(), any())).thenReturn(false);
        when(appointmentMapper.toDTO(any())).thenReturn(new AppointmentDTO());

        appointmentService.save(dto);

        verify(notificationService, never()).notify(any());
    }

    @Test
    void update_skipsAvailabilityAndConflictValidationWhenNewStatusIsNotBlocking() {

        LocalDate date = LocalDate.now().plusDays(30);
        LocalDateTime outOfWindowStart = date.atTime(8, 0);
        AppointmentDTO dto = buildValidDto(outOfWindowStart);
        dto.setStatus(AppointmentStatus.CANCELLED);

        Appointment existing = new Appointment();
        existing.setId(APPOINTMENT_ID);
        existing.setCompanyId(COMPANY_ID);
        existing.setStatus(AppointmentStatus.SCHEDULED);

        when(appointmentRepository.findById(APPOINTMENT_ID)).thenReturn(Optional.of(existing));
        when(appointmentMapper.toDTO(any())).thenReturn(new AppointmentDTO());

        appointmentService.update(APPOINTMENT_ID, dto);

        assertThat(existing.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        verify(appointmentRepository, org.mockito.Mockito.never()).existsConflict(any(), any(), any(), any(), any(), any());
    }

    @Test
    void update_validatesConflictWhenNewStatusIsBlocking() {

        LocalDate date = LocalDate.now().plusDays(30);
        LocalDateTime startAt = date.atTime(10, 0);
        AppointmentDTO dto = buildValidDto(startAt);
        dto.setStatus(AppointmentStatus.CONFIRMED);

        Appointment existing = new Appointment();
        existing.setId(APPOINTMENT_ID);
        existing.setCompanyId(COMPANY_ID);
        existing.setStatus(AppointmentStatus.SCHEDULED);

        when(appointmentRepository.findById(APPOINTMENT_ID)).thenReturn(Optional.of(existing));
        when(appointmentRepository.existsConflict(eq(COMPANY_ID), eq(PROFESSIONAL_ID), any(), any(), any(), eq(APPOINTMENT_ID))).thenReturn(true);

        assertThatThrownBy(() -> appointmentService.update(APPOINTMENT_ID, dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("ocupado");
    }

    @Test
    void update_notifiesRescheduleWhenStartAtChanges() {

        LocalDate date = LocalDate.now().plusDays(30);
        LocalDateTime newStartAt = date.atTime(10, 0);
        LocalDateTime previousStartAt = date.atTime(9, 0);

        Person clientPerson = new Person();
        clientPerson.setName("Maria Cliente");

        Client client = new Client();
        client.setId(CLIENT_ID);
        client.setUserId("user-1");
        client.setPerson(clientPerson);

        AppointmentDTO dto = buildValidDto(newStartAt, client);
        dto.setStatus(AppointmentStatus.SCHEDULED);

        Appointment existing = new Appointment();
        existing.setId(APPOINTMENT_ID);
        existing.setCompanyId(COMPANY_ID);
        existing.setStatus(AppointmentStatus.SCHEDULED);
        existing.setStartAt(previousStartAt);

        User user = new User();
        user.setId("user-1");
        user.setEmail("maria@teste.com");
        user.setName("Maria Cliente");

        when(appointmentRepository.findById(APPOINTMENT_ID)).thenReturn(Optional.of(existing));
        when(appointmentRepository.existsConflict(eq(COMPANY_ID), eq(PROFESSIONAL_ID), any(), any(), any(), eq(APPOINTMENT_ID))).thenReturn(false);
        when(userRepository.findById("user-1")).thenReturn(Optional.of(user));
        when(appointmentMapper.toDTO(any())).thenReturn(new AppointmentDTO());

        appointmentService.update(APPOINTMENT_ID, dto);

        ArgumentCaptor<NotificationEvent> captor = ArgumentCaptor.forClass(NotificationEvent.class);
        verify(notificationService).notify(captor.capture());

        NotificationEvent event = captor.getValue();
        assertThat(event.getType()).isEqualTo(NotificationEventType.APPOINTMENT_RESCHEDULED);
        assertThat(event.getPreviousStartAt()).isEqualTo(previousStartAt);
        assertThat(event.getAppointmentStartAt()).isEqualTo(newStartAt);
    }

    @Test
    void update_keepsThePriceAndDurationTheAppointmentWasBookedWith() {

        LocalDateTime startAt = LocalDate.now().minusDays(1).atTime(10, 0);
        AppointmentDTO dto = buildValidDto(startAt);
        dto.setStatus(AppointmentStatus.COMPLETED);
        Appointment existing = existingAppointment(startAt);

        AppointmentServiceItem booked = new AppointmentServiceItem();
        booked.setServiceOfferingId(SERVICE_ID);
        booked.setPrice(40.0);
        booked.setDurationMinutes(45);
        when(appointmentServiceItemRepository.findByAppointmentIdOrderByExecutionOrderAsc(APPOINTMENT_ID)).thenReturn(List.of(booked));

        appointmentService.update(APPOINTMENT_ID, dto);

        verify(appointmentServiceItemRepository).saveAll(org.mockito.ArgumentMatchers.<Iterable<AppointmentServiceItem>>argThat(items -> {
            AppointmentServiceItem item = items.iterator().next();
            return item.getPrice() == 40.0 && item.getDurationMinutes() == 45;
        }));
        assertThat(existing.getEndAt()).isEqualTo(startAt.plusMinutes(45));
        assertThat(existing.getStatus()).isEqualTo(AppointmentStatus.COMPLETED);
    }

    @Test
    void update_refusesToCompleteAnAppointmentThatHasNotStarted() {

        LocalDateTime startAt = LocalDate.now().plusDays(30).atTime(10, 0);
        AppointmentDTO dto = buildValidDto(startAt);
        dto.setStatus(AppointmentStatus.COMPLETED);
        existingAppointment(startAt);

        assertThatThrownBy(() -> appointmentService.update(APPOINTMENT_ID, dto)).hasMessageContaining("ainda não começou");
        verify(appointmentRepository, never()).save(any());
    }

    private Appointment pastAppointment(AppointmentStatus status) {

        Appointment appointment = new Appointment();
        appointment.setId(APPOINTMENT_ID);
        appointment.setCompanyId(COMPANY_ID);
        appointment.setStatus(status);
        appointment.setStartAt(businessClock.now().minusHours(1));

        return appointment;
    }

    @Test
    void registerOutcome_marksNoShowWithoutNotifyingAnyone() {

        authenticateAs("COMPANY_ADMIN", COMPANY_ID);
        Appointment appointment = pastAppointment(AppointmentStatus.CONFIRMED);
        when(appointmentRepository.findByIdInAndCompanyId(List.of(APPOINTMENT_ID), COMPANY_ID)).thenReturn(List.of(appointment));

        appointmentService.registerOutcome(List.of(APPOINTMENT_ID), AppointmentStatus.NO_SHOW);

        assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.NO_SHOW);
        verify(notificationService, never()).notify(any());
    }

    @Test
    void registerOutcome_correctsAnAutomaticallyCompletedAppointment() {

        Appointment appointment = pastAppointment(AppointmentStatus.COMPLETED);
        when(appointmentRepository.findByIdIn(List.of(APPOINTMENT_ID))).thenReturn(List.of(appointment));

        appointmentService.registerOutcome(List.of(APPOINTMENT_ID), AppointmentStatus.NO_SHOW);

        assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.NO_SHOW);
    }

    @Test
    void registerOutcome_refusesFutureAndCancelledAppointmentsAndOtherStatuses() {

        List<String> ids = List.of(APPOINTMENT_ID);
        Appointment future = pastAppointment(AppointmentStatus.SCHEDULED);
        future.setStartAt(businessClock.now().plusHours(1));
        Appointment cancelled = pastAppointment(AppointmentStatus.CANCELLED);
        when(appointmentRepository.findByIdIn(ids)).thenReturn(List.of(future), List.of(cancelled));

        assertThatThrownBy(() -> appointmentService.registerOutcome(ids, AppointmentStatus.COMPLETED)).hasMessageContaining("ainda não começou");
        assertThatThrownBy(() -> appointmentService.registerOutcome(ids, AppointmentStatus.COMPLETED)).hasMessageContaining("cancelado");
        assertThatThrownBy(() -> appointmentService.registerOutcome(ids, AppointmentStatus.CANCELLED)).isInstanceOf(BusinessException.class);
        verify(appointmentRepository, never()).saveAll(any());
    }

    @Test
    void cancelMany_recordsThatTheCompanyCancelled() {

        authenticateAs("COMPANY_ADMIN", COMPANY_ID);
        Appointment appointment = pastAppointment(AppointmentStatus.SCHEDULED);
        when(appointmentRepository.findByIdInAndCompanyId(List.of(APPOINTMENT_ID), COMPANY_ID)).thenReturn(List.of(appointment));

        appointmentService.cancelMany(List.of(APPOINTMENT_ID));

        assertThat(appointment.getCancelledBy()).isEqualTo(CancelledBy.COMPANY);
        assertThat(appointment.getCancelledByUserId()).isEqualTo("user-1");
        assertThat(appointment.getCancelledAt()).isNotNull();
    }

    @Test
    void cancelMine_recordsThatTheClientCancelled() {

        authenticateAs("CLIENT", null);
        Appointment appointment = pastAppointment(AppointmentStatus.SCHEDULED);
        when(appointmentRepository.findMineById(APPOINTMENT_ID, "user-1")).thenReturn(Optional.of(appointment));

        appointmentService.cancelMine(APPOINTMENT_ID);

        assertThat(appointment.getCancelledBy()).isEqualTo(CancelledBy.CLIENT);
        assertThat(appointment.getCancelledByUserId()).isEqualTo("user-1");
    }

    @Test
    void cancelMine_cannotEraseANoShow() {

        authenticateAs("CLIENT", null);
        Appointment appointment = pastAppointment(AppointmentStatus.NO_SHOW);
        when(appointmentRepository.findMineById(APPOINTMENT_ID, "user-1")).thenReturn(Optional.of(appointment));

        assertThatThrownBy(() -> appointmentService.cancelMine(APPOINTMENT_ID)).isInstanceOf(BusinessException.class);
        assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.NO_SHOW);
    }

    @Test
    void cancelMany_throwsWhenNoIdsProvided() {

        assertThatThrownBy(() -> appointmentService.cancelMany(List.of()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Nenhum agendamento");
    }

    @Test
    void cancelMany_throwsWhenAnyAppointmentIsCompleted() {

        Appointment completed = new Appointment();
        completed.setId(APPOINTMENT_ID);
        completed.setStatus(AppointmentStatus.COMPLETED);

        when(appointmentRepository.findByIdIn(List.of(APPOINTMENT_ID))).thenReturn(List.of(completed));

        assertThatThrownBy(() -> appointmentService.cancelMany(List.of(APPOINTMENT_ID)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("concluido");
    }

    @Test
    void cancelMany_cancelsEligibleAppointments() {

        Appointment scheduled = new Appointment();
        scheduled.setId(APPOINTMENT_ID);
        scheduled.setStatus(AppointmentStatus.SCHEDULED);

        when(appointmentRepository.findByIdIn(List.of(APPOINTMENT_ID))).thenReturn(List.of(scheduled));

        appointmentService.cancelMany(List.of(APPOINTMENT_ID));

        assertThat(scheduled.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        verify(appointmentRepository).saveAll(List.of(scheduled));
    }

    @Test
    void cancelMany_scopesLookupByCompanyForNonMasterAdmin() {

        authenticateAs("COMPANY_ADMIN", COMPANY_ID);

        Appointment scheduled = new Appointment();
        scheduled.setId(APPOINTMENT_ID);
        scheduled.setCompanyId(COMPANY_ID);
        scheduled.setStatus(AppointmentStatus.SCHEDULED);

        when(appointmentRepository.findByIdInAndCompanyId(List.of(APPOINTMENT_ID), COMPANY_ID)).thenReturn(List.of(scheduled));

        appointmentService.cancelMany(List.of(APPOINTMENT_ID));

        assertThat(scheduled.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        verify(appointmentRepository, org.mockito.Mockito.never()).findByIdIn(any());
    }

    @Test
    void returnsQuarterHourSlotsThatFitWithinTheAvailabilityWindow() {
        LocalDate date = LocalDate.now().plusDays(30);
        DayOfWeek dayOfWeek = date.getDayOfWeek();

        Professional professional = new Professional();
        professional.setId(PROFESSIONAL_ID);

        ServiceOffering service = new ServiceOffering();
        service.setId(SERVICE_ID);
        service.setDurationMinutes(30);

        Availability availability = new Availability();
        availability.setProfessionalId(PROFESSIONAL_ID);
        availability.setDayWeek(dayOfWeek);
        availability.setStartTime(LocalTime.of(9, 0));
        availability.setEndTime(LocalTime.of(10, 0));

        when(professionalRepository.findByIdAndCompanyId(PROFESSIONAL_ID, COMPANY_ID))
                .thenReturn(Optional.of(professional));
        when(serviceOfferingRepository.findByIdInAndCompanyId(List.of(SERVICE_ID), COMPANY_ID))
                .thenReturn(List.of(service));
        when(availabilityRepository.findByProfessionalIdAndDayWeekAndCompanyIdOrderByStartTimeAsc(
                PROFESSIONAL_ID, dayOfWeek, COMPANY_ID))
                .thenReturn(List.of(availability));
        when(appointmentRepository.findByCompanyIdAndProfessionalIdAndStatusInAndStartAtLessThanAndEndAtGreaterThan(
                eq(COMPANY_ID), eq(PROFESSIONAL_ID), any(), any(), any()))
                .thenReturn(List.of());

        List<String> slots = appointmentService.findAvailableSlots(
                PROFESSIONAL_ID, date, List.of(SERVICE_ID), COMPANY_ID, null);

        assertThat(slots).containsExactly("09:00", "09:15", "09:30");
    }

    private ScheduleBlock block(LocalDateTime startAt, LocalDateTime endAt) {
        ScheduleBlock block = new ScheduleBlock();
        block.setStartAt(startAt);
        block.setEndAt(endAt);
        return block;
    }

    @Test
    void findAvailableSlots_hidesOnlyTheSlotsThatTouchABlock() {

        LocalDate date = LocalDate.now().plusDays(30);
        buildAvailabilityForSlots(date, LocalTime.of(9, 0), LocalTime.of(12, 0));

        when(scheduleBlockRepository.findOverlapping(COMPANY_ID, PROFESSIONAL_ID, date.atStartOfDay(), date.plusDays(1).atStartOfDay()))
                .thenReturn(List.of(block(date.atTime(10, 0), date.atTime(11, 0))));

        List<String> slots = appointmentService.findAvailableSlots(PROFESSIONAL_ID, date, List.of(SERVICE_ID), COMPANY_ID, null);

        // 30-minute service: 09:30 ends exactly when the block starts, 11:00 starts exactly when it ends
        assertThat(slots).containsExactly("09:00", "09:15", "09:30", "11:00", "11:15", "11:30");
    }

    @Test
    void findAvailableSlots_isEmptyWhenAMultiDayBlockCoversTheDate() {

        LocalDate date = LocalDate.now().plusDays(30);
        buildAvailabilityForSlots(date, LocalTime.of(9, 0), LocalTime.of(12, 0));

        when(scheduleBlockRepository.findOverlapping(any(), any(), any(), any()))
                .thenReturn(List.of(block(date.minusDays(3).atStartOfDay(), date.plusDays(3).atStartOfDay())));

        assertThat(appointmentService.findAvailableSlots(PROFESSIONAL_ID, date, List.of(SERVICE_ID), COMPANY_ID, null)).isEmpty();
    }

    private void buildAvailabilityForSlots(LocalDate date, LocalTime start, LocalTime end) {

        Professional professional = new Professional();
        professional.setId(PROFESSIONAL_ID);

        ServiceOffering service = new ServiceOffering();
        service.setId(SERVICE_ID);
        service.setDurationMinutes(30);

        Availability availability = new Availability();
        availability.setStartTime(start);
        availability.setEndTime(end);

        when(professionalRepository.findByIdAndCompanyId(PROFESSIONAL_ID, COMPANY_ID)).thenReturn(Optional.of(professional));
        when(serviceOfferingRepository.findByIdInAndCompanyId(List.of(SERVICE_ID), COMPANY_ID)).thenReturn(List.of(service));
        when(availabilityRepository.findByProfessionalIdAndDayWeekAndCompanyIdOrderByStartTimeAsc(PROFESSIONAL_ID, date.getDayOfWeek(), COMPANY_ID))
                .thenReturn(List.of(availability));
    }

    @Test
    void save_throwsWhenThePeriodIsBlocked() {

        LocalDateTime startAt = LocalDate.now().plusDays(30).atTime(10, 0);
        AppointmentDTO dto = buildValidDto(startAt);

        when(scheduleBlockRepository.findOverlapping(COMPANY_ID, PROFESSIONAL_ID, startAt, startAt.plusMinutes(30)))
                .thenReturn(List.of(block(startAt, startAt.plusHours(2))));

        assertThatThrownBy(() -> appointmentService.save(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("bloqueado");
        verify(appointmentRepository, never()).save(any());
    }

    @Test
    void saveCustomer_throwsWhenThePeriodIsBlocked() {

        LocalDateTime startAt = LocalDate.now().plusDays(30).atTime(10, 0);
        buildAvailabilityForSlots(startAt.toLocalDate(), LocalTime.of(9, 0), LocalTime.of(12, 0));

        CustomerAppointmentRequest request = new CustomerAppointmentRequest();
        request.setCompanyId(COMPANY_ID);
        request.setProfessionalId(PROFESSIONAL_ID);
        request.setServiceIds(List.of(SERVICE_ID));
        request.setStartAt(startAt);

        when(scheduleBlockRepository.findOverlapping(COMPANY_ID, PROFESSIONAL_ID, startAt, startAt.plusMinutes(30)))
                .thenReturn(List.of(block(startAt, startAt.plusHours(2))));

        assertThatThrownBy(() -> appointmentService.saveCustomer(request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("bloqueado");
        verify(appointmentRepository, never()).save(any());
    }

    private Appointment existingAppointment(LocalDateTime startAt) {

        Professional professional = new Professional();
        professional.setId(PROFESSIONAL_ID);

        Appointment existing = new Appointment();
        existing.setId(APPOINTMENT_ID);
        existing.setCompanyId(COMPANY_ID);
        existing.setProfessional(professional);
        existing.setStatus(AppointmentStatus.SCHEDULED);
        existing.setStartAt(startAt);
        existing.setEndAt(startAt.plusMinutes(30));

        when(appointmentRepository.findById(APPOINTMENT_ID)).thenReturn(Optional.of(existing));

        return existing;
    }

    @Test
    void update_canStillConfirmAnAppointmentBookedBeforeTheBlock() {

        LocalDateTime startAt = LocalDate.now().plusDays(30).atTime(10, 0);
        AppointmentDTO dto = buildValidDto(startAt);
        dto.setStatus(AppointmentStatus.CONFIRMED);
        Appointment existing = existingAppointment(startAt);

        // lenient: the point is that the block is not even consulted here
        org.mockito.Mockito.lenient().when(scheduleBlockRepository.findOverlapping(any(), any(), any(), any()))
                .thenReturn(List.of(block(startAt, startAt.plusHours(2))));

        appointmentService.update(APPOINTMENT_ID, dto);

        assertThat(existing.getStatus()).isEqualTo(AppointmentStatus.CONFIRMED);
    }

    @Test
    void update_throwsWhenReschedulingIntoABlockedPeriod() {

        LocalDateTime startAt = LocalDate.now().plusDays(30).atTime(10, 0);
        AppointmentDTO dto = buildValidDto(startAt);
        existingAppointment(startAt.minusHours(1));

        when(scheduleBlockRepository.findOverlapping(COMPANY_ID, PROFESSIONAL_ID, startAt, startAt.plusMinutes(30)))
                .thenReturn(List.of(block(startAt, startAt.plusHours(2))));

        assertThatThrownBy(() -> appointmentService.update(APPOINTMENT_ID, dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("bloqueado");
    }

    @Test
    void update_throwsWhenReactivatingACancelledAppointmentInABlockedPeriod() {

        LocalDateTime startAt = LocalDate.now().plusDays(30).atTime(10, 0);
        AppointmentDTO dto = buildValidDto(startAt);
        dto.setStatus(AppointmentStatus.SCHEDULED);
        existingAppointment(startAt).setStatus(AppointmentStatus.CANCELLED);

        when(scheduleBlockRepository.findOverlapping(COMPANY_ID, PROFESSIONAL_ID, startAt, startAt.plusMinutes(30)))
                .thenReturn(List.of(block(startAt, startAt.plusHours(2))));

        assertThatThrownBy(() -> appointmentService.update(APPOINTMENT_ID, dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("bloqueado");
    }

    private Appointment mineAppointment(AppointmentStatus status) {

        Person person = new Person();
        person.setName("Ana");

        Professional professional = new Professional();
        professional.setId(PROFESSIONAL_ID);
        professional.setPerson(person);

        Appointment appointment = new Appointment();
        appointment.setId(APPOINTMENT_ID);
        appointment.setCompanyId(COMPANY_ID);
        appointment.setProfessional(professional);
        appointment.setStartAt(LocalDateTime.of(2026, 12, 1, 10, 0));
        appointment.setEndAt(LocalDateTime.of(2026, 12, 1, 10, 30));
        appointment.setStatus(status);
        appointment.setVersion(4);
        return appointment;
    }

    @Test
    void findMineCalendar_returnsGoogleLinkAndIcsMatchingTheEmailedInvite() {

        authenticateAs("CLIENT", null);

        Company company = new Company();
        company.setTradeName("Studio X");

        ServiceOffering service = new ServiceOffering();
        service.setName("Corte");
        AppointmentServiceItem item = new AppointmentServiceItem();
        item.setServiceOffering(service);

        when(appointmentRepository.findMineById(APPOINTMENT_ID, "user-1")).thenReturn(Optional.of(mineAppointment(AppointmentStatus.SCHEDULED)));
        when(companyRepository.findById(COMPANY_ID)).thenReturn(Optional.of(company));
        when(appointmentServiceItemRepository.findByAppointmentIdOrderByExecutionOrderAsc(APPOINTMENT_ID)).thenReturn(List.of(item));

        CustomerAppointmentCalendarDTO calendar = appointmentService.findMineCalendar(APPOINTMENT_ID);

        assertThat(calendar.fileName()).isEqualTo("agendamento.ics");
        assertThat(calendar.googleCalendarUrl()).contains("text=Agendamento%20-%20Studio%20X").contains("dates=20261201T100000/20261201T103000");
        assertThat(calendar.ics())
                .contains("METHOD:PUBLISH")
                .contains("UID:" + APPOINTMENT_ID + "@softix-schedule")
                .contains("SEQUENCE:4")
                .contains("DTSTART:20261201T130000Z")
                .contains("Profissional: Ana\\nServicos: Corte");
    }

    @Test
    void findMineCalendar_rejectsACancelledAppointment() {

        authenticateAs("CLIENT", null);

        when(appointmentRepository.findMineById(APPOINTMENT_ID, "user-1")).thenReturn(Optional.of(mineAppointment(AppointmentStatus.CANCELLED)));

        assertThatThrownBy(() -> appointmentService.findMineCalendar(APPOINTMENT_ID))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("cancelado");
    }

    @Test
    void findMineCalendar_returnsNotFoundForAnotherUsersAppointment() {

        authenticateAs("CLIENT", null);

        when(appointmentRepository.findMineById(APPOINTMENT_ID, "user-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> appointmentService.findMineCalendar(APPOINTMENT_ID))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("nao encontrado");
    }
}
