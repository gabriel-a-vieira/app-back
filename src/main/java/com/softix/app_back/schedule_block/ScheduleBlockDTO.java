package com.softix.app_back.schedule_block;

import com.softix.app_back.company.Company;
import com.softix.app_back.professional.Professional;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.apache.commons.lang3.StringUtils;

import java.time.LocalDateTime;

@Data
public class ScheduleBlockDTO {

    private String id;

    private String companyId;

    private String companyName;

    /** Blank/null blocks every professional of the company. */
    private String professionalId;

    private String professionalName;

    @NotNull(message = "Início do bloqueio é obrigatório")
    private LocalDateTime startAt;

    @NotNull(message = "Fim do bloqueio é obrigatório")
    private LocalDateTime endAt;

    @Size(max = 200, message = "Motivo deve ter no máximo 200 caracteres")
    private String reason;

    /**
     * Only filled when saving: active appointments already booked inside the
     * period. They are kept, so the user has to be told to review them.
     */
    private Long affectedAppointments;

    public ScheduleBlockDTO() {}

    public ScheduleBlockDTO(ScheduleBlock block) {

        this.id = block.getId();
        this.companyId = block.getCompanyId();
        this.startAt = block.getStartAt();
        this.endAt = block.getEndAt();
        this.reason = block.getReason();

        Company company = block.getCompany();

        if (company != null) {
            this.companyName = StringUtils.defaultIfBlank(company.getTradeName(), company.getLegalName());
        }

        Professional professional = block.getProfessional();

        if (professional != null) {
            this.professionalId = professional.getId();
            this.professionalName = professional.getPerson() != null ? professional.getPerson().getName() : null;
        }

    }

}
