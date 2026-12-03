package com.enterprise.copilot.controller;

import com.enterprise.copilot.common.Result;
import com.enterprise.copilot.service.ChatFeedbackService;
import com.enterprise.copilot.service.ChatFeedbackService.BadcaseDetail;
import com.enterprise.copilot.service.ChatFeedbackService.BadcaseSummary;
import com.enterprise.copilot.service.ChatFeedbackService.Category;
import com.enterprise.copilot.service.ChatFeedbackService.RegressionCase;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/feedback")
@RequiredArgsConstructor
public class ChatFeedbackController {
    private final ChatFeedbackService feedback;

    @PostMapping("/{turnId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void vote(@PathVariable UUID turnId, @Valid @RequestBody VoteRequest request, Principal principal) {
        feedback.vote(turnId, principal.getName(), request.helpful());
    }

    @GetMapping("/badcases")
    public Result<List<BadcaseSummary>> list(@RequestParam(defaultValue = "30") @Min(1) @Max(100) int limit) {
        return Result.success(feedback.listBadcases(limit));
    }

    @GetMapping("/badcases/{turnId}")
    public Result<BadcaseDetail> detail(@PathVariable UUID turnId) {
        return Result.success(feedback.badcase(turnId));
    }

    @PostMapping("/badcases/{turnId}/triage")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void triage(@PathVariable UUID turnId, @Valid @RequestBody TriageRequest request, Principal principal) {
        feedback.triage(turnId, principal.getName(), request.category(), request.question(),
                request.expectedClauseIds(), request.rationale());
    }

    @GetMapping("/badcases/{turnId}/regression")
    public List<RegressionCase> regression(@PathVariable UUID turnId) {
        return List.of(feedback.exportRegression(turnId));
    }

    public record VoteRequest(@NotNull Boolean helpful) {
    }

    public record TriageRequest(@NotNull Category category, @Size(max = 500) String question,
                                @Size(max = 8) List<@NotBlank @Size(max = 64) String> expectedClauseIds,
                                @NotBlank @Size(max = 500) String rationale) {
    }
}
