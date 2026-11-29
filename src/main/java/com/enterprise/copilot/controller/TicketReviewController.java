package com.enterprise.copilot.controller;

import com.enterprise.copilot.common.Result;
import com.enterprise.copilot.service.TicketReviewService;
import com.enterprise.copilot.service.TicketReviewService.Decision;
import com.enterprise.copilot.service.TicketReviewService.PendingTicket;
import com.enterprise.copilot.service.TicketReviewService.ReviewReceipt;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/tickets")
@RequiredArgsConstructor
public class TicketReviewController {

    private final TicketReviewService reviews;

    @GetMapping("/pending")
    public Result<List<PendingTicket>> listPending(@RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return Result.success(reviews.listPending(limit));
    }

    @PostMapping("/{ticketNo}/review")
    public Result<ReviewReceipt> review(@PathVariable @NotBlank @Size(max = 32) String ticketNo,
                                        @Valid @RequestBody ReviewRequest request, Principal principal) {
        return Result.success(reviews.review(ticketNo, principal.getName(), Decision.valueOf(request.decision()),
                request.reason()));
    }

    public record ReviewRequest(
            @NotBlank(message = "审核结果不能为空")
            @Pattern(regexp = "APPROVED|REJECTED", message = "审核结果必须是 APPROVED 或 REJECTED") String decision,
            @NotBlank(message = "审核原因不能为空")
            @Size(max = 255, message = "审核原因不能超过 255 个字符") String reason) {
    }
}
