package com.softix.app_back.report;

import com.softix.app_back.permission.CrudAction;
import com.softix.app_back.permission.RequiresPermission;
import com.softix.app_back.permission.SystemModule;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping("/report")
@RequiredArgsConstructor
public class ReportController {

    private final ReportService reportService;

    /** Both dates are inclusive. */
    @RequiresPermission(module = SystemModule.REPORT, action = CrudAction.LIST)
    @GetMapping("/overview")
    public ReportOverviewDTO overview(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
                                      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
                                      @RequestParam(required = false) String companyId,
                                      @RequestParam(required = false) String professionalId) {
        return reportService.overview(dateFrom, dateTo, companyId, professionalId);
    }

}
