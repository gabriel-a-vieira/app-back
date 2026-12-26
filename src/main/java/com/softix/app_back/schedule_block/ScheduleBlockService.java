package com.softix.app_back.schedule_block;

import com.softix.app_back.appointment.AppointmentRepository;
import com.softix.app_back.appointment.AppointmentStatus;
import com.softix.app_back.professional.Professional;
import com.softix.app_back.professional.ProfessionalRepository;
import com.softix.app_back.shared.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import utils.security.SecurityUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ScheduleBlockService {

    private static final List<AppointmentStatus> ACTIVE_STATUSES = List.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED);

    private static final LocalDateTime BEGINNING_OF_TIME = LocalDate.of(1970, 1, 1).atStartOfDay();

    private final ScheduleBlockRepository scheduleBlockRepository;

    private final ProfessionalRepository professionalRepository;

    private final AppointmentRepository appointmentRepository;

    @Transactional(readOnly = true)
    public Page<ScheduleBlockDTO> findAll(String search, boolean includePast, String companyId, Pageable pageable) {

        LocalDateTime endsAfter = includePast ? BEGINNING_OF_TIME : LocalDate.now().atStartOfDay();

        return scheduleBlockRepository.findAdvanced(SecurityUtils.resolveCompanyId(companyId), search, endsAfter, pageable).map(ScheduleBlockDTO::new);

    }

    @Transactional(readOnly = true)
    public ScheduleBlockDTO findById(String id) {
        return new ScheduleBlockDTO(findBlock(id));
    }

    @Transactional
    public ScheduleBlockDTO save(ScheduleBlockDTO dto) {

        String companyId = SecurityUtils.resolveCompanyId(dto.getCompanyId());

        if (StringUtils.isBlank(companyId)) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Empresa não informada");
        }

        ScheduleBlock block = new ScheduleBlock();
        block.setCompanyId(companyId);

        return applyAndSave(block, dto);

    }

    @Transactional
    public ScheduleBlockDTO update(String id, ScheduleBlockDTO dto) {
        return applyAndSave(findBlock(id), dto);
    }

    @Transactional
    public void deleteMany(List<String> ids) {

        if (ids == null || ids.isEmpty()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "Nenhum bloqueio informado");
        }

        List<ScheduleBlock> blocks = SecurityUtils.isMasterAdmin()
                ? scheduleBlockRepository.findByIdIn(ids)
                : scheduleBlockRepository.findByIdInAndCompanyId(ids, SecurityUtils.companyId());

        scheduleBlockRepository.deleteAll(blocks);

    }

    private ScheduleBlockDTO applyAndSave(ScheduleBlock block, ScheduleBlockDTO dto) {

        String companyId = block.getCompanyId();

        if (!dto.getStartAt().isBefore(dto.getEndAt())) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "O início do bloqueio deve ser anterior ao fim");
        }

        block.setProfessional(findProfessional(dto.getProfessionalId(), companyId));
        block.setStartAt(dto.getStartAt());
        block.setEndAt(dto.getEndAt());
        block.setReason(StringUtils.trimToNull(dto.getReason()));

        scheduleBlockRepository.save(block);

        ScheduleBlockDTO saved = new ScheduleBlockDTO(block);
        saved.setAffectedAppointments(appointmentRepository.countInPeriod(companyId, saved.getProfessionalId(), ACTIVE_STATUSES, block.getStartAt(), block.getEndAt()));

        return saved;

    }

    /** Hibernate's tenant filter doesn't apply to lookups by id, so the company is checked explicitly. */
    private ScheduleBlock findBlock(String id) {

        return (SecurityUtils.isMasterAdmin()
                ? scheduleBlockRepository.findById(id)
                : scheduleBlockRepository.findByIdAndCompanyId(id, SecurityUtils.companyId()))
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "Bloqueio não encontrado"));

    }

    private Professional findProfessional(String professionalId, String companyId) {

        if (StringUtils.isBlank(professionalId)) {
            return null;
        }

        return professionalRepository.findByIdAndCompanyId(professionalId, companyId)
                .orElseThrow(() -> new BusinessException(HttpStatus.BAD_REQUEST, "Profissional não encontrado"));

    }

}
