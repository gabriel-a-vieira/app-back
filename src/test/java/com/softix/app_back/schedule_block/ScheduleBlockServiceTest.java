package com.softix.app_back.schedule_block;

import com.softix.app_back.appointment.AppointmentRepository;
import com.softix.app_back.config.JWTUserData;
import com.softix.app_back.person.Person;
import com.softix.app_back.professional.Professional;
import com.softix.app_back.professional.ProfessionalRepository;
import com.softix.app_back.shared.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers who a block applies to (one professional vs. the whole company), the
 * period validation, the warning about appointments already booked, and that a
 * company can never read or change another company's blocks.
 */
@ExtendWith(MockitoExtension.class)
class ScheduleBlockServiceTest {

    private static final String COMPANY_ID = "company-1";
    private static final String OTHER_COMPANY_ID = "company-2";
    private static final String PROFESSIONAL_ID = "prof-1";
    private static final String BLOCK_ID = "block-1";
    private static final LocalDateTime START = LocalDateTime.of(2030, 12, 24, 0, 0);
    private static final LocalDateTime END = LocalDateTime.of(2030, 12, 26, 0, 0);

    @Mock
    private ScheduleBlockRepository scheduleBlockRepository;

    @Mock
    private ProfessionalRepository professionalRepository;

    @Mock
    private AppointmentRepository appointmentRepository;

    @InjectMocks
    private ScheduleBlockService scheduleBlockService;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(String role, String companyId) {
        JWTUserData user = JWTUserData.builder().userId("user-1").companyId(companyId).role(role).email("user@softix.com").build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
    }

    private ScheduleBlockDTO dto(String professionalId) {
        ScheduleBlockDTO dto = new ScheduleBlockDTO();
        dto.setProfessionalId(professionalId);
        dto.setStartAt(START);
        dto.setEndAt(END);
        dto.setReason("  Férias  ");
        return dto;
    }

    @Test
    void save_withoutProfessionalBlocksTheWholeCompanyAndReportsAffectedAppointments() {

        authenticateAs("COMPANY_ADMIN", COMPANY_ID);
        when(appointmentRepository.countInPeriod(eq(COMPANY_ID), isNull(), any(), eq(START), eq(END))).thenReturn(3L);

        ScheduleBlockDTO saved = scheduleBlockService.save(dto(" "));

        ArgumentCaptor<ScheduleBlock> captor = ArgumentCaptor.forClass(ScheduleBlock.class);
        verify(scheduleBlockRepository).save(captor.capture());
        assertThat(captor.getValue().getProfessional()).isNull();
        assertThat(captor.getValue().getCompanyId()).isEqualTo(COMPANY_ID);
        assertThat(captor.getValue().getReason()).isEqualTo("Férias");
        assertThat(saved.getAffectedAppointments()).isEqualTo(3L);
    }

    @Test
    void save_forOneProfessionalCountsOnlyTheirAppointments() {

        authenticateAs("COMPANY_ADMIN", COMPANY_ID);

        Person person = new Person();
        person.setName("Ana");
        Professional professional = new Professional();
        professional.setId(PROFESSIONAL_ID);
        professional.setPerson(person);

        when(professionalRepository.findByIdAndCompanyId(PROFESSIONAL_ID, COMPANY_ID)).thenReturn(Optional.of(professional));
        when(appointmentRepository.countInPeriod(eq(COMPANY_ID), eq(PROFESSIONAL_ID), any(), eq(START), eq(END))).thenReturn(1L);

        ScheduleBlockDTO saved = scheduleBlockService.save(dto(PROFESSIONAL_ID));

        assertThat(saved.getProfessionalName()).isEqualTo("Ana");
        assertThat(saved.getAffectedAppointments()).isEqualTo(1L);
    }

    @Test
    void save_ignoresTheCompanySentByACompanyAdmin() {

        authenticateAs("COMPANY_ADMIN", COMPANY_ID);
        ScheduleBlockDTO dto = dto(null);
        dto.setCompanyId(OTHER_COMPANY_ID);

        assertThat(scheduleBlockService.save(dto).getCompanyId()).isEqualTo(COMPANY_ID);
    }

    @Test
    void save_requiresMasterAdminToInformTheCompany() {

        authenticateAs("MASTER_ADMIN", null);

        assertThatThrownBy(() -> scheduleBlockService.save(dto(null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Empresa");
    }

    @Test
    void save_rejectsAnEmptyPeriod() {

        authenticateAs("COMPANY_ADMIN", COMPANY_ID);
        ScheduleBlockDTO dto = dto(null);
        dto.setEndAt(START);

        assertThatThrownBy(() -> scheduleBlockService.save(dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("anterior ao fim");
        verify(scheduleBlockRepository, never()).save(any());
    }

    @Test
    void save_rejectsAProfessionalFromAnotherCompany() {

        authenticateAs("COMPANY_ADMIN", COMPANY_ID);
        when(professionalRepository.findByIdAndCompanyId(PROFESSIONAL_ID, COMPANY_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> scheduleBlockService.save(dto(PROFESSIONAL_ID)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Profissional");
    }

    @Test
    void update_returnsNotFoundForAnotherCompanysBlock() {

        authenticateAs("COMPANY_ADMIN", COMPANY_ID);
        when(scheduleBlockRepository.findByIdAndCompanyId(BLOCK_ID, COMPANY_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> scheduleBlockService.update(BLOCK_ID, dto(null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("não encontrado");
        verify(scheduleBlockRepository, never()).findById(any());
    }

    @Test
    void deleteMany_isScopedToTheUsersCompany() {

        authenticateAs("COMPANY_ADMIN", COMPANY_ID);
        ScheduleBlock block = new ScheduleBlock();
        when(scheduleBlockRepository.findByIdInAndCompanyId(List.of(BLOCK_ID), COMPANY_ID)).thenReturn(List.of(block));

        scheduleBlockService.deleteMany(List.of(BLOCK_ID));

        verify(scheduleBlockRepository).deleteAll(List.of(block));
        verify(scheduleBlockRepository, never()).findByIdIn(any());
    }

}
