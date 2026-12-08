package com.enterprise.copilot.controller;

import com.enterprise.copilot.common.Result;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.LocalDate;

@RestController
@ConditionalOnProperty(prefix = "copilot.audit.report", name = "base-url")
public class AuditReportController {
    private final RestClient reports;

    public AuditReportController(@Value("${copilot.audit.report.base-url}") String baseUrl) {
        var transport = new SimpleClientHttpRequestFactory();
        transport.setConnectTimeout(Duration.ofSeconds(2));
        transport.setReadTimeout(Duration.ofSeconds(5));
        this.reports = RestClient.builder().baseUrl(baseUrl).requestFactory(transport).build();
    }

    @GetMapping("/api/admin/audit/reports/daily")
    public Result<JsonNode> daily(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        try {
            var report = reports.get().uri("/internal/audit/reports/daily?date={date}", date)
                    .retrieve().body(JsonNode.class);
            if (report == null || !report.isObject()) {
                throw new RestClientException("Invalid audit report response");
            }
            return Result.success(report);
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "审计报表暂不可用", exception);
        }
    }
}
