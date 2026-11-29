package com.enterprise.copilot.controller;

import com.enterprise.copilot.common.Result;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    @GetMapping("/csrf")
    public Result<CsrfInfo> csrf(CsrfToken csrfToken) {
        return Result.success(new CsrfInfo(csrfToken.getHeaderName(), csrfToken.getParameterName(),
                csrfToken.getToken()));
    }

    @GetMapping("/session")
    public Result<SessionInfo> session(HttpServletRequest request, CsrfToken csrfToken) {
        String role = request.isUserInRole("SUPPORT") ? "SUPPORT" : "CUSTOMER";
        return Result.success(new SessionInfo(request.getUserPrincipal().getName(), role,
                csrfToken.getHeaderName(), csrfToken.getToken()));
    }

    public record CsrfInfo(String headerName, String parameterName, String token) {
    }

    public record SessionInfo(String userId, String role, String csrfHeader, String csrfToken) {
    }
}
