package com.softix.app_back.appointment;

import lombok.RequiredArgsConstructor;
import com.softix.app_back.appointment.customer_appointment.CustomerAppointmentCalendarDTO;
import com.softix.app_back.appointment.customer_appointment.CustomerAppointmentDTO;
import com.softix.app_back.appointment.customer_appointment.CustomerAppointmentRequest;
import com.softix.app_back.permission.CrudAction;
import com.softix.app_back.permission.RequiresPermission;
import com.softix.app_back.permission.SystemModule;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/appointment")
@RequiredArgsConstructor
public class AppointmentController {

    private final AppointmentService appointmentService;

    @RequiresPermission(module = SystemModule.APPOINTMENT, action = CrudAction.LIST)
    @GetMapping
    public Page<AppointmentDTO> findAll(@RequestParam(required = false) String search, @RequestParam(required = false) String status, @RequestParam(required = false) String clientId, @RequestParam(required = false) String professionalId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo, @RequestParam(required = false) String companyId, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) {

        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "startAt"));

        return appointmentService.findAll(search, status, clientId, professionalId, dateFrom, dateTo, companyId, pageable);

    }

    @RequiresPermission(module = SystemModule.APPOINTMENT, action = CrudAction.LIST)
    @GetMapping("/awaiting-outcome")
    public Page<AppointmentDTO> findAwaitingOutcome(@RequestParam(required = false) String search, @RequestParam(required = false) String companyId, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) {

        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "startAt"));

        return appointmentService.findAwaitingOutcome(search, companyId, pageable);

    }

    @RequiresPermission(module = SystemModule.APPOINTMENT, action = CrudAction.LIST)
    @GetMapping("/{id}")
    public AppointmentDTO findById(@PathVariable String id) {
        return appointmentService.findById(id);
    }

    @RequiresPermission(module = SystemModule.APPOINTMENT, action = CrudAction.CREATE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AppointmentDTO create(@Valid @RequestBody AppointmentDTO dto) {
        return appointmentService.save(dto);
    }

    @RequiresPermission(module = SystemModule.APPOINTMENT, action = CrudAction.UPDATE)
    @PutMapping("/{id}")
    public AppointmentDTO update(@PathVariable String id, @Valid @RequestBody AppointmentDTO dto) {
        return appointmentService.update(id, dto);
    }

    @RequiresPermission(module = SystemModule.APPOINTMENT, action = CrudAction.UPDATE)
    @PatchMapping("/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void registerOutcome(@Valid @RequestBody AppointmentStatusRequest request) {
        appointmentService.registerOutcome(request.ids(), request.status());
    }

    @RequiresPermission(module = SystemModule.APPOINTMENT, action = CrudAction.DELETE)
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelMany(@RequestBody List<String> ids) {
        appointmentService.cancelMany(ids);
    }

    @GetMapping("/available-slots")
    public List<String> findAvailableSlots(@RequestParam String professionalId, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, @RequestParam List<String> serviceIds, @RequestParam(required = false) String companyId, @RequestParam(required = false) String ignoreAppointmentId) {
        return appointmentService.findAvailableSlots(professionalId, date, serviceIds, companyId, ignoreAppointmentId);
    }

    @PostMapping("/customer")
    @ResponseStatus(HttpStatus.CREATED)
    public CustomerAppointmentDTO createCustomerAppointment(@Valid @RequestBody CustomerAppointmentRequest request) {
        return appointmentService.saveCustomer(request);
    }


    @GetMapping("/mine")
    public Page<CustomerAppointmentDTO> findMine(@RequestParam(defaultValue = "0") int page,
                                                 @RequestParam(defaultValue = "10") int size) {

        Pageable pageable = PageRequest.of(page, size);
        return appointmentService.findMine(pageable);

    }


    @GetMapping("/mine/{id}")
    public CustomerAppointmentDTO findMineById(@PathVariable String id) {
        return appointmentService.findMineById(id);
    }


    @GetMapping("/mine/{id}/calendar")
    public CustomerAppointmentCalendarDTO findMineCalendar(@PathVariable String id) {
        return appointmentService.findMineCalendar(id);
    }

    @PatchMapping("/mine/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelMine(@PathVariable String id) {
        appointmentService.cancelMine(id);
    }

}