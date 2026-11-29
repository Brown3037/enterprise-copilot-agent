package com.enterprise.copilot.controller;

import com.enterprise.copilot.common.Result;
import com.enterprise.copilot.notification.TicketNotificationService;
import com.enterprise.copilot.notification.TicketNotificationService.InboxNotification;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final TicketNotificationService notifications;

    @GetMapping
    public Result<List<InboxNotification>> list(@RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit,
                                                Principal principal) {
        return Result.success(notifications.listForUser(principal.getName(), limit));
    }
}
