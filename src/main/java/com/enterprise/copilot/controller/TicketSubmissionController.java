package com.enterprise.copilot.controller;

import com.enterprise.copilot.common.Result;
import com.enterprise.copilot.service.AfterSalesTicketService;
import com.enterprise.copilot.service.AfterSalesTicketService.TicketResult;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.Locale;

@RestController
@RequestMapping("/api/tickets")
@RequiredArgsConstructor
public class TicketSubmissionController {

    private final AfterSalesTicketService tickets;
    private final MeterRegistry meters;

    @PostMapping("/confirm")
    public Result<TicketResult> confirm(@Valid @RequestBody Confirmation request, Principal principal) {
        var sample = Timer.start(meters);
        String outcome = "error";
        try {
            var result = tickets.createConfirmedTicket(principal.getName(), request.orderNo().toUpperCase(Locale.ROOT),
                    request.ticketType(), request.reason().strip());
            outcome = result.status().name().toLowerCase(Locale.ROOT);
            return Result.success(result);
        } finally {
            sample.stop(meters.timer("copilot.ticket.confirmed.submit", "outcome", outcome));
        }
    }

    public record Confirmation(
            @NotBlank(message = "请输入订单编号")
            @Pattern(regexp = "(?i)ORD-[A-Z0-9][A-Z0-9-]{0,27}", message = "订单编号格式不正确") String orderNo,
            @NotBlank(message = "请选择申请类型")
            @Pattern(regexp = "REFUND|EXCHANGE|COMPLAINT", message = "申请类型无效") String ticketType,
            @NotBlank(message = "请输入申请原因")
            @Size(max = 255, message = "申请原因不能超过 255 个字符") String reason) {
    }
}
