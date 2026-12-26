package com.softix.app_back.appointment;

import com.softix.app_back.client.Client;
import com.softix.app_back.company.CompanyRepository;
import com.softix.app_back.config.JWTUserData;
import com.softix.app_back.notification.NotificationEvent;
import com.softix.app_back.notification.NotificationService;
import com.softix.app_back.person.Person;
import com.softix.app_back.professional.Professional;
import com.softix.app_back.user.User;
import com.softix.app_back.user.UserRepository;
import com.softix.app_back.user.UserRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

/** Covers who is told about each appointment change, and in which role. */
@ExtendWith(MockitoExtension.class)
class AppointmentNotifierTest {

    private static final String COMPANY_ID = "company-1";
    private static final LocalDateTime START = LocalDateTime.of(2030, 1, 10, 14, 0);

    @Mock
    private UserRepository userRepository;

    @Mock
    private CompanyRepository companyRepository;

    @Mock
    private AppointmentServiceItemRepository appointmentServiceItemRepository;

    @Mock
    private NotificationService notificationService;

    @InjectMocks
    private AppointmentNotifier notifier;

    @BeforeEach
    void setUp() {
        user("client");
        user("pro-a");
        user("pro-b");
        admins(user("admin"));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void created_byTheClient_tellsClientProfessionalAndAdmins() {

        loginAs("client");

        notifier.created(appointment("pro-a"), List.of());

        assertThat(sent()).containsExactlyInAnyOrder(
                "CREATED CLIENT client", "CREATED PROFESSIONAL pro-a", "CREATED COMPANY_ADMIN admin");
        assertThat(events()).allMatch(NotificationEvent::isChangedByClient);
    }

    @Test
    void created_byAnAdmin_doesNotTellThatAdmin() {

        loginAs("admin");

        notifier.created(appointment("pro-a"), List.of());

        assertThat(sent()).containsExactlyInAnyOrder("CREATED CLIENT client", "CREATED PROFESSIONAL pro-a");
        assertThat(events()).noneMatch(NotificationEvent::isChangedByClient);
    }

    @Test
    void cancelled_byTheProfessional_tellsOnlyTheOthers() {

        loginAs("pro-a");

        notifier.cancelled(appointment("pro-a"));

        assertThat(sent()).containsExactlyInAnyOrder("CANCELLED CLIENT client", "CANCELLED COMPANY_ADMIN admin");
    }

    @Test
    void anAdminWhoAlsoAttends_getsASingleMessage() {

        loginAs("client");

        notifier.created(appointment("admin"), List.of());

        assertThat(sent()).containsExactlyInAnyOrder("CREATED CLIENT client", "CREATED PROFESSIONAL admin");
    }

    @Test
    void staffIsToldEvenWhenTheClientHasNoAccount() {

        loginAs("admin");
        Appointment appointment = appointment("pro-a");
        appointment.getClient().setUserId(null);

        notifier.created(appointment, List.of());

        assertThat(sent()).containsExactly("CREATED PROFESSIONAL pro-a");
    }

    @Test
    void updated_withANewTime_isARescheduleForEveryone() {

        loginAs("someone-else");

        notifier.updated(appointment("pro-a"), List.of(), START.minusDays(1), professional("pro-a"), AppointmentStatus.SCHEDULED);

        assertThat(sent()).containsExactlyInAnyOrder(
                "RESCHEDULED CLIENT client", "RESCHEDULED PROFESSIONAL pro-a", "RESCHEDULED COMPANY_ADMIN admin");
    }

    @Test
    void updated_withANewProfessional_tellsBothProfessionals() {

        loginAs("admin");

        notifier.updated(appointment("pro-b"), List.of(), START, professional("pro-a"), AppointmentStatus.SCHEDULED);

        assertThat(sent()).containsExactlyInAnyOrder("REASSIGNED PROFESSIONAL pro-a", "CREATED PROFESSIONAL pro-b");
    }

    @Test
    void updated_withANewProfessionalAndTime_showsThePreviousProfessionalTheTimeTheyKnew() {

        loginAs("someone-else");
        LocalDateTime previous = START.minusDays(1);

        notifier.updated(appointment("pro-b"), List.of(), previous, professional("pro-a"), AppointmentStatus.SCHEDULED);

        assertThat(sent()).containsExactlyInAnyOrder("RESCHEDULED CLIENT client", "REASSIGNED PROFESSIONAL pro-a",
                "CREATED PROFESSIONAL pro-b", "RESCHEDULED COMPANY_ADMIN admin");
        assertThat(events()).filteredOn(e -> e.getRecipientName().equals("pro-a"))
                .extracting(NotificationEvent::getAppointmentStartAt).containsExactly(previous);
    }

    @Test
    void updated_toCancelled_tellsTheProfessionalWhoHadIt() {

        loginAs("admin");
        Appointment appointment = appointment("pro-b");
        appointment.setStatus(AppointmentStatus.CANCELLED);

        notifier.updated(appointment, List.of(), START, professional("pro-a"), AppointmentStatus.SCHEDULED);

        assertThat(sent()).containsExactlyInAnyOrder("CANCELLED CLIENT client", "CANCELLED PROFESSIONAL pro-a");
    }

    @Test
    void updated_reactivatingACancelledAppointment_isANewBooking() {

        loginAs("admin");

        notifier.updated(appointment("pro-a"), List.of(), START, professional("pro-a"), AppointmentStatus.CANCELLED);

        assertThat(sent()).containsExactlyInAnyOrder("CREATED CLIENT client", "CREATED PROFESSIONAL pro-a");
    }

    @Test
    void updated_withoutTimeOrProfessionalChange_tellsNobody() {

        loginAs("admin");

        notifier.updated(appointment("pro-a"), List.of(), START, professional("pro-a"), AppointmentStatus.SCHEDULED);

        assertThat(sent()).isEmpty();
    }

    private List<NotificationEvent> events() {
        ArgumentCaptor<NotificationEvent> captor = ArgumentCaptor.forClass(NotificationEvent.class);
        verify(notificationService, atLeast(0)).notify(captor.capture());
        return captor.getAllValues();
    }

    private List<String> sent() {
        return events().stream()
                .map(e -> e.getType().name().replace("APPOINTMENT_", "") + " " + e.getAudience() + " " + e.getRecipientName())
                .toList();
    }

    private User user(String id) {
        User user = new User();
        user.setId(id);
        user.setName(id);
        user.setEmail(id + "@teste.com");
        lenient().when(userRepository.findById(id)).thenReturn(Optional.of(user));
        return user;
    }

    private void admins(User... admins) {
        lenient().when(userRepository.findByCompanyIdAndRole(COMPANY_ID, UserRole.COMPANY_ADMIN)).thenReturn(List.of(admins));
    }

    private void loginAs(String userId) {
        JWTUserData user = JWTUserData.builder().userId(userId).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
    }

    private Professional professional(String userId) {
        Professional professional = new Professional();
        professional.setId("professional-" + userId);
        professional.setUserId(userId);
        return professional;
    }

    private Appointment appointment(String professionalUserId) {
        Person person = new Person();
        person.setName("client");
        Client client = new Client();
        client.setUserId("client");
        client.setPerson(person);
        Appointment appointment = new Appointment();
        appointment.setId("apt-1");
        appointment.setCompanyId(COMPANY_ID);
        appointment.setClient(client);
        appointment.setProfessional(professional(professionalUserId));
        appointment.setStatus(AppointmentStatus.SCHEDULED);
        appointment.setStartAt(START);
        appointment.setEndAt(START.plusMinutes(30));
        return appointment;
    }

}
