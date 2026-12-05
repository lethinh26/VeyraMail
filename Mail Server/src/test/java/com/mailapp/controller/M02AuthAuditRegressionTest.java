package com.mailapp.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mailapp.dto.ChangePasswordRequest;
import com.mailapp.dto.LoginRequest;
import com.mailapp.dto.RegisterRequest;
import com.mailapp.model.Role;
import com.mailapp.model.User;
import com.mailapp.repository.UserRepository;
import com.mailapp.security.JwtProvider;
import com.mailapp.service.AdminService;
import com.mailapp.service.SystemSettingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Bộ test hồi quy kiểm toán Module M02 (EP-A1..EP-A4).
 * Các test cốt lõi chứng minh:
 * - Token cũ ở mọi thiết bị lập tức vô hiệu (401) sau khi đổi mật khẩu hoặc Admin reset mật khẩu.
 * - Sai Content-Type trả 415 UNSUPPORTED_MEDIA_TYPE (không 500).
 * - Payload JSON quá lớn (>64KB) trả 413 PAYLOAD_TOO_LARGE.
 * - Chuẩn hóa Unicode NFC và từ chối ký tự điều khiển trong fullName.
 * - Rate limit đăng ký mới theo IP trả 429 + Retry-After.
 * - Race condition đăng ký trùng và đổi mật khẩu đồng thời.
 * - Từ chối JWT alg=none và payload bị chỉnh sửa.
 */
@SpringBootTest(properties = {
        "mailapp.auth.register-rate-limit.max-attempts=3",
        "spring.datasource.url=jdbc:h2:mem:m02_audit_db;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=none"
})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class M02AuthAuditRegressionTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private SystemSettingService systemSettingService;
    @Autowired private AdminService adminService;

    @BeforeEach
    void setUp() {
        systemSettingService.updateSetting("ALLOW_REGISTRATION", "true");
        systemSettingService.setMaintenanceMode(false);
    }

    @Test
    @DisplayName("M02-REG-01: Token cũ (cả thiết bị hiện tại và thiết bị khác) phải bị 401 ngay sau khi đổi mật khẩu")
    void oldJwtBecomesInvalidImmediatelyAfterPasswordChange() throws Exception {
        String username = "m02_rev_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        User user = createActiveUser(username, "OldSecret123!", Role.USER);

        String tokenDeviceA = loginAndGetToken(username, "OldSecret123!", "198.51.100.11");
        String tokenDeviceB = loginAndGetToken(username, "OldSecret123!", "198.51.100.12");

        MvcResult changeResult = mockMvc.perform(post("/api/auth/change-password")
                        .with(req -> { req.setRemoteAddr("198.51.100.11"); return req; })
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenDeviceA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ChangePasswordRequest("OldSecret123!", "NewSecret456!"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn();

        JsonNode json = objectMapper.readTree(changeResult.getResponse().getContentAsString());
        String freshToken = json.get("accessToken").asText();

        // Token cũ trên cả thiết bị A và thiết bị B phải bị từ chối 401
        mockMvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenDeviceA))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenDeviceB))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        // Token mới cấp sau khi đổi mật khẩu vẫn truy cập /me bình thường
        mockMvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + freshToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(username));
    }

    @Test
    @DisplayName("M02-REG-02: Token cũ phải bị 401 ngay sau khi Admin đặt lại mật khẩu người dùng")
    void oldJwtBecomesInvalidImmediatelyAfterAdminResetPassword() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        User admin = createActiveUser("m02_adm_" + suffix, "AdminPass123!", Role.ADMIN);
        User target = createActiveUser("m02_usr_" + suffix, "UserPass123!", Role.USER);

        String targetToken = loginAndGetToken(target.getUsername(), "UserPass123!", "198.51.100.13");
        mockMvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + targetToken))
                .andExpect(status().isOk());

        adminService.resetPassword(admin, target.getId(), "198.51.100.13");

        mockMvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + targetToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    @DisplayName("M02-REG-03: Sai Content-Type trả 415 UNSUPPORTED_MEDIA_TYPE (không 500)")
    void wrongContentTypeReturns415UnsupportedMediaType() throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .with(req -> { req.setRemoteAddr("198.51.100.14"); return req; })
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("username=abc"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        mockMvc.perform(post("/api/auth/login")
                        .with(req -> { req.setRemoteAddr("198.51.100.14"); return req; })
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("username=abc"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    @DisplayName("M02-REG-04: Payload JSON quá lớn trên /api/auth/** trả 413 PAYLOAD_TOO_LARGE")
    void oversizedAuthPayloadReturns413PayloadTooLarge() throws Exception {
        String hugePayload = "{\"username\":\"biguser\",\"password\":\"Pass1234!\",\"email\":\"big@test.com\",\"fullName\":\""
                + "A".repeat(70_000) + "\"}";

        mockMvc.perform(post("/api/auth/register")
                        .with(req -> { req.setRemoteAddr("198.51.100.15"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hugePayload))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }

    @Test
    @DisplayName("M02-REG-05: Đăng ký chuẩn hóa Unicode NFC và từ chối ký tự điều khiển trong fullName")
    void registerNormalizesUnicodeNfcAndRejectsControlCharacters() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String nfdName = Normalizer.normalize("Nguyễn Văn Cường", Normalizer.Form.NFD);
        String nfcName = Normalizer.normalize("Nguyễn Văn Cường", Normalizer.Form.NFC);
        assertNotEquals(nfdName, nfcName, "Chuỗi test NFD phải khác NFC về mã điểm");

        RegisterRequest validNfd = new RegisterRequest(
                "nfc_" + suffix, "nfc_" + suffix + "@test.com", "StrongPass123!", "  " + nfdName + "  ", null);
        mockMvc.perform(post("/api/auth/register")
                        .with(req -> { req.setRemoteAddr("198.51.100.16"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validNfd)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.fullName").value(nfcName));

        User saved = userRepository.findByUsername("nfc_" + suffix).orElseThrow();
        assertEquals(nfcName, saved.getFullName());

        RegisterRequest withControlChar = new RegisterRequest(
                "ctl_" + suffix, "ctl_" + suffix + "@test.com", "StrongPass123!", "Bad\u0007Control", null);
        mockMvc.perform(post("/api/auth/register")
                        .with(req -> { req.setRemoteAddr("198.51.100.17"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(withControlChar)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    @DisplayName("M02-REG-06: Rate limit đăng ký mới theo IP trả 429 TOO_MANY_ATTEMPTS kèm Retry-After")
    void registerRateLimitsSuccessfulRegistrationsPerIp() throws Exception {
        String ip = "198.51.100.77";
        for (int i = 0; i < 3; i++) {
            String u = "rl_reg_" + i + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            RegisterRequest req = new RegisterRequest(u, u + "@test.com", "StrongPass123!", "User " + i, null);
            mockMvc.perform(post("/api/auth/register")
                            .with(r -> { r.setRemoteAddr(ip); return r; })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(req)))
                    .andExpect(status().isCreated());
        }

        String u4 = "rl_reg_4_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        RegisterRequest req4 = new RegisterRequest(u4, u4 + "@test.com", "StrongPass123!", "User 4", null);
        mockMvc.perform(post("/api/auth/register")
                        .with(r -> { r.setRemoteAddr(ip); return r; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req4)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_ATTEMPTS"));
    }

    @Test
    @DisplayName("M02-REG-07: Race 2 request đăng ký trùng username khác hoa/thường phải ra 1 cái 201 và 1 cái 409 (không 500)")
    void concurrentDuplicateRegistrationReturns409Not500() throws Exception {
        String base = "race_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> c1 = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                RegisterRequest req = new RegisterRequest(base, base + "_1@test.com", "StrongPass123!", "Race 1", null);
                return mockMvc.perform(post("/api/auth/register")
                                .with(r -> { r.setRemoteAddr("198.51.100.31"); return r; })
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(req)))
                        .andReturn().getResponse().getStatus();
            };
            Callable<Integer> c2 = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                RegisterRequest req = new RegisterRequest(base.toUpperCase(), base + "_2@test.com", "StrongPass123!", "Race 2", null);
                return mockMvc.perform(post("/api/auth/register")
                                .with(r -> { r.setRemoteAddr("198.51.100.32"); return r; })
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(req)))
                        .andReturn().getResponse().getStatus();
            };
            Future<Integer> f1 = pool.submit(c1);
            Future<Integer> f2 = pool.submit(c2);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            List<Integer> statuses = List.of(f1.get(15, TimeUnit.SECONDS), f2.get(15, TimeUnit.SECONDS));
            assertTrue(statuses.contains(201), "Một request phải thành công 201, thực tế: " + statuses);
            assertTrue(statuses.contains(409), "Request trùng phải trả 409, thực tế: " + statuses);
            assertFalse(statuses.contains(500), "Không được trả 500: " + statuses);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("M02-REG-08: Từ chối JWT alg=none và JWT bị sửa payload bằng 401 UNAUTHORIZED")
    void forgedAlgNoneAndTamperedJwtAreRejectedWith401() throws Exception {
        User user = createActiveUser("m02_jwt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10), "Pass1234!", Role.USER);
        String validToken = jwtProvider.generateToken(user);

        // 1. alg=none
        String headerNone = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = validToken.split("\\.")[1];
        String algNoneToken = headerNone + "." + payload + ".";

        mockMvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + algNoneToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        // 2. Payload bị sửa role thành ADMIN nhưng giữ nguyên chữ ký cũ
        String[] parts = validToken.split("\\.");
        String decodedPayload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        String tamperedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(decodedPayload.replace("\"USER\"", "\"ADMIN\"").getBytes(StandardCharsets.UTF_8));
        String tamperedToken = parts[0] + "." + tamperedPayload + "." + parts[2];

        mockMvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + tamperedToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    @DisplayName("M02-REG-09: Hai request đổi mật khẩu đồng thời phải tuần tự hóa, đúng 1 thành công (200) và 1 thất bại (400)")
    void concurrentChangePasswordOnlyOneSucceeds() throws Exception {
        String username = "m02_cp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        createActiveUser(username, "InitPass123!", Role.USER);
        String token = loginAndGetToken(username, "InitPass123!", "198.51.100.41");

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> c1 = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/auth/change-password")
                                .with(r -> { r.setRemoteAddr("198.51.100.41"); return r; })
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(new ChangePasswordRequest("InitPass123!", "NewPassA123!"))))
                        .andReturn().getResponse().getStatus();
            };
            Callable<Integer> c2 = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/auth/change-password")
                                .with(r -> { r.setRemoteAddr("198.51.100.42"); return r; })
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(new ChangePasswordRequest("InitPass123!", "NewPassB456!"))))
                        .andReturn().getResponse().getStatus();
            };
            Future<Integer> f1 = pool.submit(c1);
            Future<Integer> f2 = pool.submit(c2);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            List<Integer> statuses = List.of(f1.get(15, TimeUnit.SECONDS), f2.get(15, TimeUnit.SECONDS));
            assertEquals(1L, statuses.stream().filter(s -> s == 200).count(),
                    "Chỉ đúng 1 request đổi mật khẩu được thành công, thực tế: " + statuses);
            assertTrue(statuses.stream().anyMatch(s -> s == 400 || s == 401),
                    "Request thứ 2 phải bị từ chối 400 hoặc 401, thực tế: " + statuses);
            assertFalse(statuses.contains(500), "Không được trả 500: " + statuses);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("M02-REG-10: Token hợp lệ nhưng user đã bị xóa khỏi DB gọi GET /api/auth/me phải trả 401")
    void deletedUserTokenReturns401OnMe() throws Exception {
        String username = "m02_del_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        User user = createActiveUser(username, "Pass1234!", Role.USER);
        String token = loginAndGetToken(username, "Pass1234!", "198.51.100.43");

        userRepository.deleteById(user.getId());

        mockMvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    private User createActiveUser(String username, String rawPassword, Role role) {
        User u = new User();
        u.setUsername(username);
        u.setPasswordHash(passwordEncoder.encode(rawPassword));
        u.setFullName("Test " + username);
        u.setEmail(username + "@example.com");
        u.setRole(role);
        u.setEnabled(true);
        u.setMustChangePassword(false);
        return userRepository.save(u);
    }

    private String loginAndGetToken(String username, String password, String ip) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .with(r -> { r.setRemoteAddr(ip); return r; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest(username, password))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
    }
}

