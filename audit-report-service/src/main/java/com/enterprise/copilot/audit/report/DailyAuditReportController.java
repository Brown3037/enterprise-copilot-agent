package com.enterprise.copilot.audit.report;

import com.enterprise.copilot.audit.report.DailyAuditReportService.DailyReport;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
class DailyAuditReportController {

    private final DailyAuditReportService reports;

    DailyAuditReportController(DailyAuditReportService reports) {
        this.reports = reports;
    }

    @GetMapping("/internal/audit/reports/daily")
    DailyReport daily(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return reports.summarize(date);
    }
}
