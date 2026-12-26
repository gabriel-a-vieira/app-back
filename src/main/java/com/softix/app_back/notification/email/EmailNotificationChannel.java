package com.softix.app_back.notification.email;

import com.softix.app_back.calendar.AppointmentCalendarEvents;
import com.softix.app_back.calendar.CalendarEvent;
import com.softix.app_back.calendar.CalendarInviteBuilder;
import com.softix.app_back.notification.NotificationAudience;
import com.softix.app_back.notification.NotificationChannel;
import com.softix.app_back.notification.NotificationEvent;
import com.softix.app_back.notification.NotificationEventType;
import com.softix.app_back.shared.email.EmailAttachment;
import com.softix.app_back.shared.email.EmailMessage;
import com.softix.app_back.shared.email.EmailSendException;
import com.softix.app_back.shared.email.EmailSender;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Slf4j
@Component
public class EmailNotificationChannel implements NotificationChannel {

    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/yyyy 'as' HH:mm");

    static final String INVITE_FILE_NAME = "agendamento.ics";

    private final EmailSender emailSender;

    private final CalendarInviteBuilder calendarInviteBuilder;

    private final String organizerEmail;

    public EmailNotificationChannel(EmailSender emailSender,
                                    CalendarInviteBuilder calendarInviteBuilder,
                                    @Value("${mail.from:}") String organizerEmail) {
        this.emailSender = emailSender;
        this.calendarInviteBuilder = calendarInviteBuilder;
        this.organizerEmail = organizerEmail;
    }

    @Override
    public void send(NotificationEvent event) {

        if (event.getRecipientEmail() == null || event.getRecipientEmail().isBlank()) {
            log.info("Notificacao {} sem e-mail de destinatario, envio ignorado", event.getType());
            return;
        }

        try {

            CalendarEvent calendarEvent = toCalendarEvent(event);

            emailSender.send(new EmailMessage(
                    event.getRecipientEmail(),
                    event.getRecipientName(),
                    subjectFor(event),
                    bodyFor(event, calendarEvent),
                    attachmentsFor(event, calendarEvent)));

            log.info("E-mail de notificacao {} enviado para {}", event.getType(), event.getRecipientEmail());

        } catch (EmailSendException e) {
            log.error("Falha ao enviar e-mail de notificacao {} para {}", event.getType(), event.getRecipientEmail(), e);
        }

    }

    /**
     * Null when the event lacks what a calendar entry needs (id/start), and for
     * admins, whose personal calendar shouldn't fill up with the whole company's
     * schedule -- the e-mail still goes out, just without invite/link.
     */
    private CalendarEvent toCalendarEvent(NotificationEvent event) {

        if (event.getAudience() == NotificationAudience.COMPANY_ADMIN || event.getAppointmentId() == null || event.getAppointmentStartAt() == null) {
            return null;
        }

        CalendarEvent calendarEvent = AppointmentCalendarEvents.of(
                event.getAppointmentId(),
                event.getAppointmentVersion(),
                event.getAppointmentStartAt(),
                event.getAppointmentEndAt(),
                event.getCompanyName(),
                event.getProfessionalName(),
                event.getServiceNames(),
                event.getCompanyAddress(),
                event.getType() == NotificationEventType.APPOINTMENT_CANCELLED || event.getType() == NotificationEventType.APPOINTMENT_REASSIGNED);

        return event.getAudience() == NotificationAudience.PROFESSIONAL
                ? AppointmentCalendarEvents.forProfessional(calendarEvent, event.getClientName(), event.getServiceNames(), event.getClientNotes())
                : calendarEvent;
    }

    private List<EmailAttachment> attachmentsFor(NotificationEvent event, CalendarEvent calendarEvent) {

        if (calendarEvent == null) {
            return List.of();
        }

        String ics = calendarInviteBuilder.buildInvite(calendarEvent, organizerEmail, event.getRecipientEmail(), event.getRecipientName());

        return List.of(new EmailAttachment(INVITE_FILE_NAME, ics.getBytes(StandardCharsets.UTF_8)));
    }

    private String subjectFor(NotificationEvent event) {

        if (event.getAudience() != NotificationAudience.CLIENT) {
            return staffSubjectFor(event);
        }

        return switch (event.getType()) {
            case APPOINTMENT_CREATED -> "Agendamento confirmado - " + event.getCompanyName();
            case APPOINTMENT_CANCELLED -> "Agendamento cancelado - " + event.getCompanyName();
            case APPOINTMENT_RESCHEDULED -> "Agendamento remarcado - " + event.getCompanyName();
            case APPOINTMENT_REASSIGNED -> throw notForClients(event);
        };
    }

    private String bodyFor(NotificationEvent event, CalendarEvent calendarEvent) {

        if (event.getAudience() != NotificationAudience.CLIENT) {
            return staffBodyFor(event, calendarEvent);
        }

        String when = event.getAppointmentStartAt() != null ? event.getAppointmentStartAt().format(DATE_TIME_FORMATTER) : "";

        return switch (event.getType()) {

            case APPOINTMENT_CREATED -> """
                    <p>Ola, %s!</p>
                    <p>Seu agendamento em <strong>%s</strong> foi confirmado para <strong>%s</strong>, com %s.</p>
                    <p>Servicos: %s</p>
                    %s""".formatted(escape(event.getRecipientName()), escape(event.getCompanyName()), when, escape(event.getProfessionalName()), escape(event.getServiceNames()), calendarSection(calendarEvent));

            case APPOINTMENT_CANCELLED -> """
                    <p>Ola, %s!</p>
                    <p>Seu agendamento em <strong>%s</strong> marcado para <strong>%s</strong> foi cancelado.</p>
                    %s""".formatted(escape(event.getRecipientName()), escape(event.getCompanyName()), when,
                    calendarEvent != null ? "<p>Se voce adicionou este horario ao seu calendario, abra o convite anexo para remove-lo.</p>\n" : "");

            case APPOINTMENT_RESCHEDULED -> {

                String previous = event.getPreviousStartAt() != null ? event.getPreviousStartAt().format(DATE_TIME_FORMATTER) : "";

                yield """
                        <p>Ola, %s!</p>
                        <p>Seu agendamento em <strong>%s</strong> foi remarcado de <strong>%s</strong> para <strong>%s</strong>, com %s.</p>
                        %s""".formatted(escape(event.getRecipientName()), escape(event.getCompanyName()), previous, when, escape(event.getProfessionalName()), calendarSection(calendarEvent));

            }

            case APPOINTMENT_REASSIGNED -> throw notForClients(event);

        };
    }

    private static IllegalArgumentException notForClients(NotificationEvent event) {
        return new IllegalArgumentException(event.getType() + " nao e enviada para clientes");
    }

    private String staffSubjectFor(NotificationEvent event) {

        String title = switch (event.getType()) {
            case APPOINTMENT_CREATED -> "Novo agendamento";
            case APPOINTMENT_CANCELLED -> "Agendamento cancelado";
            case APPOINTMENT_RESCHEDULED -> "Agendamento remarcado";
            case APPOINTMENT_REASSIGNED -> "Agendamento transferido";
        };

        return title + " - " + clientName(event) + ", " + format(event.getAppointmentStartAt());
    }

    private String staffBodyFor(NotificationEvent event, CalendarEvent calendarEvent) {

        String author = event.isChangedByClient() ? "pelo cliente" : "pelo estabelecimento";

        String intro = switch (event.getType()) {
            case APPOINTMENT_CREATED -> "Novo agendamento feito " + author + ".";
            case APPOINTMENT_CANCELLED -> "Um agendamento foi cancelado " + author + ". O horario voltou a ficar livre.";
            case APPOINTMENT_RESCHEDULED -> "Um agendamento foi remarcado " + author + ".";
            case APPOINTMENT_REASSIGNED -> "Um agendamento seu foi transferido para outro profissional.";
        };

        StringBuilder details = new StringBuilder();

        addDetail(details, "Cliente", clientName(event));
        addDetail(details, "Horario anterior", event.getType() == NotificationEventType.APPOINTMENT_RESCHEDULED ? format(event.getPreviousStartAt()) : null);
        addDetail(details, "Horario", format(event.getAppointmentStartAt()));
        addDetail(details, event.getType() == NotificationEventType.APPOINTMENT_REASSIGNED ? "Novo profissional" : "Profissional", event.getProfessionalName());
        addDetail(details, "Servicos", event.getServiceNames());
        addDetail(details, "Observacoes", event.getClientNotes());
        addDetail(details, "Preferencia", event.isClientPrefersSilence() ? "Atendimento em silencio" : null);

        String calendar = "";

        if (calendarEvent != null) {
            calendar = calendarEvent.cancelled()
                    ? "<p>Se este horario esta no seu calendario, abra o convite anexo para remove-lo.</p>\n"
                    : calendarSection(calendarEvent);
        }

        return "<p>Ola, %s!</p>\n<p>%s</p>\n<ul>\n%s</ul>\n%s".formatted(escape(event.getRecipientName()), intro, details, calendar);
    }

    private static void addDetail(StringBuilder details, String label, String value) {

        if (value != null && !value.isBlank()) {
            details.append("<li>").append(label).append(": <strong>").append(escape(value)).append("</strong></li>\n");
        }
    }

    private static String clientName(NotificationEvent event) {
        return event.getClientName() != null && !event.getClientName().isBlank() ? event.getClientName() : "Cliente";
    }

    private static String format(LocalDateTime dateTime) {
        return dateTime != null ? dateTime.format(DATE_TIME_FORMATTER) : "";
    }

    /** Names and notes are typed by users, so they can't go into the HTML as they are. */
    private static String escape(String value) {
        return value == null ? "" : HtmlUtils.htmlEscape(value, "UTF-8");
    }

    private String calendarSection(CalendarEvent calendarEvent) {

        if (calendarEvent == null) {
            return "";
        }

        String googleUrl = calendarInviteBuilder.buildGoogleCalendarUrl(calendarEvent).replace("&", "&amp;");

        return """
                <p><a href="%s">Adicionar ao Google Agenda</a></p>
                <p>Usa iPhone, Outlook ou outro calendario? Abra o convite anexo (%s).</p>
                """.formatted(googleUrl, INVITE_FILE_NAME);
    }

}
