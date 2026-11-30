package com.enterprise.copilot.security;

import com.enterprise.copilot.controller.AuthController;
import com.enterprise.copilot.controller.LoginPageController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(properties = {
        "copilot.security.customer-1001-password=customer-test",
        "copilot.security.support-password=support-test"
})
@ContextConfiguration(classes = {SpringSecurityConfig.class, LoginPageController.class, AuthController.class})
class LoginPageTest {

    private static final Pattern CSRF_INPUT = Pattern.compile(
            "<input\\b(?=[^>]*\\btype=\"hidden\")(?=[^>]*\\bname=\"_csrf\")[^>]*\\bvalue=\"([^\"]+)\"");

    @Autowired
    private MockMvc mvc;

    @ParameterizedTest
    @CsvSource({"U1001,customer-test,CUSTOMER", "S1001,support-test,SUPPORT"})
    void submitsTheAnonymousLoginFormForEitherRole(String user, String password, String role) throws Exception {
        var form = getLoginForm();
        var login = mvc.perform(post("/login").session(form.session())
                        .param("username", user).param("password", password).param("_csrf", form.csrf()))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/")).andReturn();
        var session = (MockHttpSession) login.getRequest().getSession(false);
        mvc.perform(get("/api/auth/session").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(user))
                .andExpect(jsonPath("$.data.role").value(role));
    }

    @Test
    void wrongPasswordReturnsToTheFormWithFeedback() throws Exception {
        var form = getLoginForm();
        mvc.perform(post("/login").session(form.session())
                        .param("username", "U1001").param("password", "incorrect").param("_csrf", form.csrf()))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login?error"));
        var response = mvc.perform(get("/login").param("error", "").session(form.session()))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("账号或密码有误，请重新输入。");
        mvc.perform(get("/api/auth/session").session(form.session())).andExpect(status().isUnauthorized());
    }

    @Test
    void logoutLandingPageShowsConfirmation() throws Exception {
        var response = mvc.perform(get("/login").param("logout", ""))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("你已安全退出。");
    }

    private LoginForm getLoginForm() throws Exception {
        var result = mvc.perform(get("/login")).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML)).andReturn();
        String html = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("action=\"/login\"", "name=\"username\"", "name=\"password\"")
                .doesNotContain("账号或密码有误，请重新输入。", "你已安全退出。");
        var field = CSRF_INPUT.matcher(html);
        assertThat(field.find()).as("the rendered login form supplies its own CSRF token").isTrue();
        return new LoginForm((MockHttpSession) result.getRequest().getSession(false), field.group(1));
    }

    private record LoginForm(MockHttpSession session, String csrf) {
    }
}
