package br.com.patarolucas.conciliador;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import java.util.Base64;
import java.util.concurrent.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = {
    "spring.profiles.active=demo", "local.registration.enabled=true", "server.address=127.0.0.1",
    "DEMO_ANA_PASSWORD=test-password-ana-123", "DEMO_BETO_PASSWORD=test-password-beto-123"
})
@AutoConfigureMockMvc
class LocalUserRegistrationHttpTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate database;
    @Autowired PasswordEncoder encoder;
    private final ObjectMapper json = new ObjectMapper();

    @AfterEach void cleanup() {
        database.update("DELETE FROM users WHERE login LIKE 'register-test-%'");
    }

    @Test void csrfValidationNormalizationAndPasswordHashing() throws Exception {
        mvc.perform(post("/api/v1/users").contentType("application/json")
                .content("{\"login\":\"register-test-csrf\",\"password\":\"valid-password-123\"}"))
            .andExpect(status().isForbidden());

        CsrfSession csrf = csrf();
        MvcResult result = mvc.perform(post("/api/v1/users").session(csrf.session())
                .header(csrf.header(), csrf.token()).contentType("application/json")
                .content("{\"login\":\" Register-Test-Alice \",\"password\":\"valid-password-123\"}"))
            .andExpect(status().isCreated()).andReturn();
        JsonNode body = json.readTree(result.getResponse().getContentAsString());
        assertEquals("register-test-alice", body.get("login").asText());
        assertFalse(body.has("password"));
        assertFalse(body.has("password_hash"));
        String hash = database.queryForObject("SELECT password_hash FROM users WHERE login=?", String.class, "register-test-alice");
        assertTrue(encoder.matches("valid-password-123", hash));
        assertEquals(0, database.queryForObject("SELECT count(*) FROM accounts WHERE owner_id=?", Integer.class, UUID.fromString(body.get("id").asText())));
        mvc.perform(get("/api/v1/accounts/" + UUID.randomUUID()).header("Authorization", basic("register-test-alice", "valid-password-123")))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/accounts/" + UUID.randomUUID()).header("Authorization", basic("register-test-alice", "wrong-password-123")))
            .andExpect(status().isUnauthorized());
    }

    @Test void invalidAndReservedCredentialsAreRejectedWithoutEchoingInput() throws Exception {
        CsrfSession csrf = csrf();
        for (String body : new String[]{
            "{\"login\":\"ab\",\"password\":\"valid-password-123\"}",
            "{\"login\":\"ana\",\"password\":\"valid-password-123\"}",
            "{\"login\":\"register-test-short\",\"password\":\"short\"}",
            "{\"login\":\"register-test-long\",\"password\":\"" + "x".repeat(73) + "\"}"
        }) {
            String response = mvc.perform(post("/api/v1/users").session(csrf.session())
                    .header(csrf.header(), csrf.token()).contentType("application/json").content(body))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
            assertFalse(response.contains("valid-password"));
            assertFalse(response.contains("short"));
        }
    }

    @Test void simultaneousDuplicateLoginCreatesOnlyOneUser() throws Exception {
        CsrfSession csrf = csrf();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> register = () -> mvc.perform(post("/api/v1/users").session(csrf.session())
                    .header(csrf.header(), csrf.token()).contentType("application/json")
                    .content("{\"login\":\"register-test-race\",\"password\":\"valid-password-123\"}"))
                .andReturn().getResponse().getStatus();
            Future<Integer> first = pool.submit(register);
            Future<Integer> second = pool.submit(register);
            int a = first.get(10, TimeUnit.SECONDS), b = second.get(10, TimeUnit.SECONDS);
            assertEquals(1, (a == 201 ? 1 : 0) + (b == 201 ? 1 : 0));
            assertEquals(1, (a == 409 ? 1 : 0) + (b == 409 ? 1 : 0));
            assertEquals(1, database.queryForObject("SELECT count(*) FROM users WHERE login=?", Integer.class, "register-test-race"));
        } finally {
            pool.shutdownNow();
        }
    }

    private CsrfSession csrf() throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/csrf")).andExpect(status().isOk()).andReturn();
        JsonNode body = json.readTree(result.getResponse().getContentAsString());
        return new CsrfSession((MockHttpSession) result.getRequest().getSession(false), body.get("headerName").asText(), body.get("token").asText());
    }

    private record CsrfSession(MockHttpSession session, String header, String token) {}
    private static String basic(String login, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((login + ":" + password).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
