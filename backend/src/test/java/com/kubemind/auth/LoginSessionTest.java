package com.kubemind.auth;

import com.kubemind.audit.AuditService;
import com.kubemind.auth.oidc.KubemindOidcProperties;
import com.kubemind.auth.oidc.KubemindOidcUserService;
import com.kubemind.config.PrivilegedFeatures;
import com.kubemind.config.SecurityConfig;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Signing in, staying signed in and signing out, through the real security filter chain. */
@SpringJUnitWebConfig(LoginSessionTest.Config.class)
class LoginSessionTest {

    private static final String PASSWORD = "current-pass";

    @Autowired private WebApplicationContext context;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder encoder;
    private MockMvc mvc;
    private User eve;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        reset(users);
        eve = new User("eve", encoder.encode(PASSWORD), "ADMIN");
        when(users.findByUsername("eve")).thenAnswer(i -> Optional.ofNullable(eve));
    }

    /** The browser's way. Spring's csrf() helper would swap out the cookie repository under test. */
    private static RequestPostProcessor xsrf(String token) {
        return request -> {
            request.setCookies(new Cookie("XSRF-TOKEN", token));
            request.addHeader("X-XSRF-TOKEN", token);
            return request;
        };
    }

    private MockHttpSession login(MockHttpSession session) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/auth/login").with(xsrf("a-token")).session(session)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"eve\",\"password\":\"" + PASSWORD + "\"}"))
            .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private void assertMe(MockHttpSession session, int expected) throws Exception {
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().is(expected));
    }

    @Test
    void staysSignedInWhileNothingChanges() throws Exception {
        MockHttpSession session = login(new MockHttpSession());
        assertMe(session, 200);
        assertMe(session, 200);
    }

    @Test
    void aDeletedAccountIsSignedOut() throws Exception {
        MockHttpSession session = login(new MockHttpSession());
        eve = null;
        assertMe(session, 401);
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void aChangedRoleEndsTheSession() throws Exception {
        MockHttpSession session = login(new MockHttpSession());
        eve.setRole("USER");
        assertMe(session, 401);
    }

    /** Also what an account deleted and created again under the same name looks like. */
    @Test
    void aPasswordResetEndsTheSession() throws Exception {
        MockHttpSession session = login(new MockHttpSession());
        eve.setPasswordHash(encoder.encode("set-by-an-admin"));
        assertMe(session, 401);
    }

    @Test
    void changingYourOwnPasswordEndsOnlyTheOtherSessions() throws Exception {
        MockHttpSession here = login(new MockHttpSession());
        MockHttpSession elsewhere = login(new MockHttpSession());

        mvc.perform(put("/api/account/password").with(xsrf("a-token")).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"a-better-pass\"}"))
            .andExpect(status().isNoContent());

        assertMe(here, 200);
        assertMe(elsewhere, 401);
    }

    @Test
    void anSsoSessionFollowsItsAccountToo() throws Exception {
        eve = User.oidcProvisioned("eve", "USER");
        var sso = user("eve").authorities(AuthorityUtils.createAuthorityList("ROLE_USER"));
        mvc.perform(get("/api/auth/me").session(new MockHttpSession()).with(sso)).andExpect(status().isOk());

        eve = null;
        mvc.perform(get("/api/auth/me").session(new MockHttpSession()).with(sso)).andExpect(status().isUnauthorized());
    }

    @Test
    void aDatabaseOutageNeitherLetsYouInNorSignsYouOut() throws Exception {
        MockHttpSession session = login(new MockHttpSession());
        when(users.findByUsername("eve")).thenThrow(new DataAccessResourceFailureException("down"));
        assertMe(session, 503);
        assertThat(session.isInvalid()).isFalse();
    }

    /** Otherwise whoever planted the id in this browser is signed in as well. */
    @Test
    void signingInChangesTheSessionId() throws Exception {
        MockHttpSession planted = new MockHttpSession();
        String before = planted.getId();
        assertThat(login(planted).getId()).isNotEqualTo(before);
    }

    @Test
    void signingOutLeavesACsrfCookieForTheNextSignIn() throws Exception {
        MockHttpSession session = login(new MockHttpSession());
        var response = mvc.perform(post("/api/auth/logout").session(session).with(xsrf("a-token")))
            .andExpect(status().isOk()).andReturn().getResponse();

        // The last one wins in a browser.
        Cookie last = null;
        for (Cookie c : response.getCookies()) if ("XSRF-TOKEN".equals(c.getName())) last = c;
        assertThat(last).isNotNull();
        assertThat(last.getValue()).isNotBlank().isNotEqualTo("a-token");
        mvc.perform(post("/api/auth/login").with(xsrf(last.getValue()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"eve\",\"password\":\"" + PASSWORD + "\"}"))
            .andExpect(status().isOk());
    }

    @Configuration
    @EnableWebMvc
    @Import({SecurityConfig.class, AuthController.class, AccountController.class, AccountSessions.class,
        DbUserDetailsService.class})
    static class Config {

        @Bean
        UserRepository userRepository() {
            return mock(UserRepository.class);
        }

        @Bean
        AccountService accountService(UserRepository users, PasswordEncoder encoder) {
            return new AccountService(users, encoder, mock(AuditService.class), "admin", "");
        }

        @Bean
        PrivilegedFeatures privilegedFeatures() {
            return mock(PrivilegedFeatures.class);
        }

        @Bean
        KubemindOidcProperties oidcProperties() {
            return mock(KubemindOidcProperties.class);
        }

        @Bean
        ClientRegistrationRepository clientRegistrations() {
            return mock(ClientRegistrationRepository.class);
        }

        @Bean
        KubemindOidcUserService oidcUserService() {
            return mock(KubemindOidcUserService.class);
        }
    }
}
