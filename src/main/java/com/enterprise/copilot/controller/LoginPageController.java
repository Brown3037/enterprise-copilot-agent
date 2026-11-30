package com.enterprise.copilot.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@RestController
public class LoginPageController {

    private final String template;

    public LoginPageController() throws IOException {
        template = new ClassPathResource("templates/login.html").getContentAsString(StandardCharsets.UTF_8);
    }

    @GetMapping(value = "/login", produces = "text/html;charset=UTF-8")
    public String login(HttpServletRequest request, CsrfToken csrf) {
        String feedback = "";
        if (request.getParameter("error") != null) {
            feedback = "<p class=\"notice error\" role=\"alert\">账号或密码有误，请重新输入。</p>";
        } else if (request.getParameter("logout") != null) {
            feedback = "<p class=\"notice\" role=\"status\">你已安全退出。</p>";
        }
        return template.replace("{{feedback}}", feedback)
                .replace("{{contextPath}}", HtmlUtils.htmlEscape(request.getContextPath()))
                .replace("{{csrfName}}", HtmlUtils.htmlEscape(csrf.getParameterName()))
                .replace("{{csrfToken}}", HtmlUtils.htmlEscape(csrf.getToken()));
    }
}
