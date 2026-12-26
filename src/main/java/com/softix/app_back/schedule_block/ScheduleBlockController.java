package com.softix.app_back.schedule_block;

import com.softix.app_back.permission.CrudAction;
import com.softix.app_back.permission.RequiresPermission;
import com.softix.app_back.permission.SystemModule;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Shares the AVAILABILITY permission: whoever manages working hours manages the exceptions to them. */
@RestController
@RequestMapping("/schedule-block")
@RequiredArgsConstructor
public class ScheduleBlockController {

    private final ScheduleBlockService scheduleBlockService;

    @RequiresPermission(module = SystemModule.AVAILABILITY, action = CrudAction.LIST)
    @GetMapping
    public Page<ScheduleBlockDTO> findAll(@RequestParam(required = false) String search,
                                          @RequestParam(defaultValue = "false") boolean includePast,
                                          @RequestParam(required = false) String companyId,
                                          @RequestParam(defaultValue = "0") int page,
                                          @RequestParam(defaultValue = "10") int size) {

        Sort.Direction direction = includePast ? Sort.Direction.DESC : Sort.Direction.ASC;

        return scheduleBlockService.findAll(search, includePast, companyId, PageRequest.of(page, size, Sort.by(direction, "startAt", "id")));

    }

    @RequiresPermission(module = SystemModule.AVAILABILITY, action = CrudAction.LIST)
    @GetMapping("/{id}")
    public ScheduleBlockDTO findById(@PathVariable String id) {
        return scheduleBlockService.findById(id);
    }

    @RequiresPermission(module = SystemModule.AVAILABILITY, action = CrudAction.CREATE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ScheduleBlockDTO create(@Valid @RequestBody ScheduleBlockDTO dto) {
        return scheduleBlockService.save(dto);
    }

    @RequiresPermission(module = SystemModule.AVAILABILITY, action = CrudAction.UPDATE)
    @PutMapping("/{id}")
    public ScheduleBlockDTO update(@PathVariable String id, @Valid @RequestBody ScheduleBlockDTO dto) {
        return scheduleBlockService.update(id, dto);
    }

    @RequiresPermission(module = SystemModule.AVAILABILITY, action = CrudAction.DELETE)
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMany(@RequestBody List<String> ids) {
        scheduleBlockService.deleteMany(ids);
    }

}
