package com.ossdigest;

import com.ossdigest.model.User;
import com.ossdigest.repository.UserRepository;
import com.ossdigest.service.AuthCodeService;
import com.ossdigest.service.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthSecurityTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private AuthCodeService authCodeService;

    @Autowired
    private UserRepository userRepository;

    @Value("${app.jwt-secret}")
    private String jwtSecret;

    @Test
    void rejectsWeakDefaultAndBlankJwtSecrets() {
        assertThatThrownBy(() -> new JwtService(""))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JwtService("short-secret"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JwtService("change-me-to-a-secure-256-bit-random-secret-key"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void isolatesSessionAndActionTokens() {
        String sessionToken = jwtService.generateToken(42L, "alice");
        String pauseToken = jwtService.generateSubscriptionActionToken(42L, 7L, "pause");

        assertThat(jwtService.parseUserId(sessionToken)).isEqualTo(42L);
        assertThatThrownBy(() -> jwtService.parseUserId(pauseToken))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> jwtService.parseSubscriptionActionToken(sessionToken, "pause"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> jwtService.parseSubscriptionActionToken(pauseToken, "unsubscribe"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(jwtService.parseSubscriptionActionToken(pauseToken, "pause").subscriptionId()).isEqualTo(7L);
    }

    @Test
    void exchangesAuthCodeOnceAndRejectsActionTokensOnApi() throws Exception {
        User u = userRepository.findByGithubId(9001L).orElseGet(() -> {
            User created = new User();
            created.setGithubId(9001L);
            created.setUsername("authsec");
            return userRepository.save(created);
        });

        String actionToken = jwtService.generateSubscriptionActionToken(u.getId(), 1L, "pause");
        mockMvc.perform(get("/api/me").header("Authorization", "Bearer " + actionToken))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/me").session(new MockHttpSession()))
                .andExpect(status().isUnauthorized());

        String code = authCodeService.issueCode(u.getId(), u.getUsername());
        mockMvc.perform(post("/api/auth/exchange")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.token").isNotEmpty());

        mockMvc.perform(post("/api/auth/exchange")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void enforcesCsrfOnWebAndNonBearerApiRequests() throws Exception {
        mockMvc.perform(post("/logout"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/logout").with(csrf()))
                .andExpect(status().is3xxRedirection());

        mockMvc.perform(post("/api/sync/trigger"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/sync/trigger")
                        .header("Authorization", "Bearer invalid-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void acceptsLegacyJjwtFormatAndRejectsJweExpiredMissingExpAndOversizedTokens() throws Exception {
        long now = Instant.now().getEpochSecond();
        String legacySession = signRawHs256(
                "{\"alg\":\"HS256\"}",
                "{\"sub\":\"42\",\"username\":\"alice\",\"purpose\":\"session\",\"iat\":" + now + ",\"exp\":" + (now + 3600) + "}"
        );
        assertThat(jwtService.parseUserId(legacySession)).isEqualTo(42L);

        String legacyAction = signRawHs256(
                "{\"alg\":\"HS256\"}",
                "{\"sub\":\"42\",\"subId\":7,\"purpose\":\"sub-action:pause\",\"iat\":" + now + ",\"exp\":" + (now + 3600) + "}"
        );
        assertThat(jwtService.parseSubscriptionActionToken(legacyAction, "pause").subscriptionId()).isEqualTo(7L);

        String expired = signRawHs256(
                "{\"alg\":\"HS256\"}",
                "{\"sub\":\"42\",\"purpose\":\"session\",\"iat\":" + (now - 7200) + ",\"exp\":" + (now - 3600) + "}"
        );
        assertThatThrownBy(() -> jwtService.parseUserId(expired))
                .isInstanceOf(JwtException.class);

        String missingExp = signRawHs256(
                "{\"alg\":\"HS256\"}",
                "{\"sub\":\"42\",\"purpose\":\"session\",\"iat\":" + now + "}"
        );
        assertThatThrownBy(() -> jwtService.parseUserId(missingExp))
                .isInstanceOf(IllegalArgumentException.class);

        String algNone = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8))
                + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"sub\":\"42\",\"purpose\":\"session\",\"exp\":" + (now + 3600) + "}").getBytes(StandardCharsets.UTF_8))
                + ".";
        assertThatThrownBy(() -> jwtService.parseUserId(algNone))
                .isInstanceOfAny(JwtException.class, IllegalArgumentException.class);

        assertThatThrownBy(() -> jwtService.parseUserId("eyJhbGciOiJSU0EtT0FFUCIsImVuYyI6IkEyNTZHQ00iLCJ6aXAiOiJERUYifQ.a.b.c.d"))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> jwtService.parseUserId("a".repeat(5000)))
                .isInstanceOf(IllegalArgumentException.class);

        String tampered = legacySession.substring(0, legacySession.length() - 2)
                + (legacySession.endsWith("AA") ? "BB" : "AA");
        assertThatThrownBy(() -> jwtService.parseUserId(tampered))
                .isInstanceOf(JwtException.class);
    }

    private String signRawHs256(String headerJson, String payloadJson) throws Exception {
        var encoder = Base64.getUrlEncoder().withoutPadding();
        String signingInput = encoder.encodeToString(headerJson.getBytes(StandardCharsets.UTF_8))
                + "." + encoder.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        byte[] keyBytes = MessageDigest.getInstance("SHA-256")
                .digest(jwtSecret.getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(keyBytes, "HmacSHA256"));
        byte[] sig = mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8));
        return signingInput + "." + encoder.encodeToString(sig);
    }
}
