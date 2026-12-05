package com.mailapp.oauth2;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mailapp.config.GoogleOAuthConfig;
import com.mailapp.controller.OAuth2Controller;
import com.mailapp.exception.AppException;
import com.mailapp.exception.ReauthRequiredException;
import com.mailapp.model.AccountStatus;
import com.mailapp.model.AuthType;
import com.mailapp.model.GmailAccount;
import com.mailapp.model.Role;
import com.mailapp.model.User;
import com.mailapp.repository.GmailAccountRepository;
import com.mailapp.repository.UserRepository;
import com.mailapp.security.AesCipher;
import com.mailapp.service.AuditLogService;
import com.mailapp.service.SystemSettingService;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Bộ test hồi quy kiểm toán Module M06 (EP-O1, EP-O2, Unlink, Admin Delete, AES & Refresh).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class M06OAuth2AuditRegressionTest {

    private MockWebServer mockServer;
    private GoogleOAuthConfig config;
    private OAuth2StateStore stateStore;
    private AesCipher aesCipher;
    private OAuth2ServiceImpl service;

    @Mock private GmailAccountRepository gmailAccountRepository;
    @Mock private UserRepository userRepository;
    @Mock private SystemSettingService systemSettingService;
    @Mock private AuditLogService auditLogService;

    private static final String KEY_OLD_B64 = Base64.getEncoder().encodeToString("01234567890123456789012345678901".getBytes(StandardCharsets.UTF_8));
    private static final String KEY_NEW_B64 = Base64.getEncoder().encodeToString("ABCDEFGHIJKLMNOPQRSTUVWXYZ012345".getBytes(StandardCharsets.UTF_8));

    @BeforeEach
    void setUp() throws Exception {
        mockServer = new MockWebServer();
        mockServer.start();

        config = new GoogleOAuthConfig();
        ReflectionTestUtils.setField(config, "clientId", "synthetic-client-id");
        ReflectionTestUtils.setField(config, "clientSecret", "synthetic-client-secret-999");
        ReflectionTestUtils.setField(config, "redirectUri", "https://localhost:8443/api/oauth2/callback");
        ReflectionTestUtils.setField(config, "authUrl", "https://accounts.google.com/o/oauth2/v2/auth");
        ReflectionTestUtils.setField(config, "tokenUrl", mockServer.url("/token").toString());
        ReflectionTestUtils.setField(config, "userinfoUrl", mockServer.url("/userinfo").toString());
        ReflectionTestUtils.setField(config, "profileUrl", mockServer.url("/profile").toString());
        ReflectionTestUtils.setField(config, "revokeUrl", mockServer.url("/revoke").toString());

        stateStore = new OAuth2StateStore();
        aesCipher = new AesCipher(KEY_NEW_B64);
        service = new OAuth2ServiceImpl(
                config, stateStore, gmailAccountRepository, userRepository,
                systemSettingService, auditLogService, aesCipher, RestClient.create());
    }

    @AfterEach
    void tearDown() throws Exception {
        mockServer.shutdown();
    }

    @Test
    @DisplayName("M06-REG-01: AES_KEY đổi hoặc giải mã lỗi phải chuyển NEEDS_REAUTH + ném ReauthRequiredException (422), KHÔNG 500")
    void aesKeyRotationTransitionsOAuthAccountToNeedsReauthInsteadOf500() {
        AesCipher oldCipher = new AesCipher(KEY_OLD_B64);
        User owner = new User(10L, "alice", "alice@example.com", Role.USER);
        GmailAccount account = new GmailAccount();
        account.setId(55L);
        account.setUser(owner);
        account.setEmail("alice.test@gmail.com");
        account.setAuthType(AuthType.OAUTH2);
        account.setStatus(AccountStatus.ACTIVE);
        account.setRefreshTokenEncrypted(oldCipher.encrypt("1//old-refresh-token-secret"));

        when(gmailAccountRepository.findById(55L)).thenReturn(Optional.of(account));
        when(gmailAccountRepository.save(any(GmailAccount.class))).thenAnswer(inv -> inv.getArgument(0));

        ReauthRequiredException ex = assertThrows(ReauthRequiredException.class,
                () -> service.getFreshAccessToken(account));
        assertEquals(AccountStatus.NEEDS_REAUTH, account.getStatus());
        assertFalse(ex.getMessage().contains("1//old-refresh-token-secret"));
        verify(auditLogService).log(eq(10L), eq("GMAIL_NEEDS_REAUTH"), anyString(), (String) isNull());
    }

    @Test
    @DisplayName("M06-REG-02: Thiếu hoặc sai định dạng GOOGLE_REDIRECT_URI phải báo 503 GOOGLE_CONFIG_MISSING (không 500 NPE)")
    void missingOrInvalidRedirectUriReturns503GoogleConfigMissing() {
        GoogleOAuthConfig badBlank = new GoogleOAuthConfig();
        ReflectionTestUtils.setField(badBlank, "clientId", "cid");
        ReflectionTestUtils.setField(badBlank, "clientSecret", "csec");
        ReflectionTestUtils.setField(badBlank, "redirectUri", "   ");

        AppException ex1 = assertThrows(AppException.class, badBlank::validateConfig);
        assertEquals(503, ex1.getStatus().value());
        assertEquals("GOOGLE_CONFIG_MISSING", ex1.getCode());

        GoogleOAuthConfig badScheme = new GoogleOAuthConfig();
        ReflectionTestUtils.setField(badScheme, "clientId", "cid");
        ReflectionTestUtils.setField(badScheme, "clientSecret", "csec");
        ReflectionTestUtils.setField(badScheme, "redirectUri", "javascript:alert(1)");

        AppException ex2 = assertThrows(AppException.class, badScheme::validateConfig);
        assertEquals(503, ex2.getStatus().value());
        assertEquals("GOOGLE_CONFIG_MISSING", ex2.getCode());
    }

    @Test
    @DisplayName("M06-REG-03: Callback HTML phải escape toàn bộ giá trị động (chống XSS) và gắn header CSP")
    void callbackHtmlEscapesDynamicValuesAndSetsCspHeader() throws Exception {
        // 1. Controller header CSP
        OAuth2Service mockService = mock(OAuth2Service.class);
        when(mockService.handleCallback(null, null, "<script>alert(1)</script>", "<img src=x onerror=alert(1)>"))
                .thenReturn("<html><body>safe</body></html>");
        OAuth2Controller controller = new OAuth2Controller(mockService);
        ResponseEntity<String> resp = controller.handleCallback(null, null, "<script>alert(1)</script>", "<img src=x onerror=alert(1)>");
        String csp = resp.getHeaders().getFirst("Content-Security-Policy");
        assertNotNull(csp, "Callback HTML phải có header Content-Security-Policy");
        assertTrue(csp.contains("default-src 'none'"), "CSP phải chặn script thực thi: " + csp);

        // 2. Service error/error_description chứa XSS payload
        String errorHtml = service.handleCallback(null, "invalid-state", "<script>alert(1)</script>", "<img src=x onerror=alert(1)>");
        assertFalse(errorHtml.contains("<script>"), "HTML không được chứa thẻ <script> thô");
        assertFalse(errorHtml.contains("onerror="), "HTML không được chứa thuộc tính sự kiện XSS thô");

        // 3. renderHtmlResult trực tiếp với chuỗi chứa HTML/XSS ở title, email và message
        Method render = OAuth2ServiceImpl.class.getDeclaredMethod(
                "renderHtmlResult", boolean.class, String.class, String.class, String.class);
        render.setAccessible(true);
        String rendered = (String) render.invoke(
                service, false, "Lỗi <script>alert(1)</script>", "x@<img src=x onerror=alert(2)>.com",
                "Chi tiết <svg onload=alert(3)> lỗi");
        assertFalse(rendered.contains("<script>alert(1)</script>"), "title phải được HTML-escape");
        assertFalse(rendered.contains("<img src=x"), "email phải được HTML-escape");
        assertFalse(rendered.contains("<svg onload=alert(3)>"), "message phải được HTML-escape");
        assertTrue(rendered.contains("&lt;script&gt;"), "Phải có chuỗi đã thoát HTML");
    }

    @Test
    @DisplayName("M06-REG-04: Mỗi lần mã hóa AES-256-GCM dùng IV/nonce ngẫu nhiên mới (không tái sử dụng IV)")
    void aesCipherGeneratesUniqueIvPerEncryption() {
        String plain = "1//synthetic-refresh-token-value";
        String enc1 = aesCipher.encrypt(plain);
        String enc2 = aesCipher.encrypt(plain);

        assertNotEquals(enc1, enc2, "Hai lần mã hóa cùng plaintext phải ra ciphertext khác nhau");
        byte[] b1 = Base64.getDecoder().decode(enc1);
        byte[] b2 = Base64.getDecoder().decode(enc2);
        byte[] iv1 = Arrays.copyOfRange(b1, 0, 12);
        byte[] iv2 = Arrays.copyOfRange(b2, 0, 12);
        assertFalse(Arrays.equals(iv1, iv2), "IV 12-byte không bao giờ được tái sử dụng");
        assertEquals(plain, aesCipher.decrypt(enc1));
        assertEquals(plain, aesCipher.decrypt(enc2));
    }

    @Test
    @DisplayName("M06-REG-05: Callback xử lý an toàn email_verified=false, thiếu refresh_token, và /token 400 invalid_grant")
    void callbackEdgeCasesEmailUnverifiedMissingRefreshAndInvalidGrant() {
        when(systemSettingService.isOAuth2LinkEnabled()).thenReturn(true);

        // Case A: email_verified = false
        var s1 = stateStore.generateLinkState(1L, "verifier-1", null);
        mockServer.enqueue(new MockResponse().setResponseCode(200)
                .addHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"tok-1\",\"expires_in\":3600,\"token_type\":\"Bearer\",\"scope\":\"https://mail.google.com/ openid email\"}"));
        mockServer.enqueue(new MockResponse().setResponseCode(200)
                .addHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"email\":\"unverified@gmail.com\",\"verified_email\":false,\"name\":\"Unverified\"}"));

        String html1 = service.handleCallback("code-1", s1.state(), null, null);
        assertTrue(html1.contains("chưa được xác thực"));
        OAuth2Service.LinkPollResponse poll1 = service.pollLink(s1.pollToken(), 1L);
        assertEquals("FAILED", poll1.status());
        assertEquals("EMAIL_NOT_VERIFIED", poll1.code());

        // Case B: /token 400 invalid_grant (code dùng lại / hết hạn)
        var s2 = stateStore.generateLinkState(1L, "verifier-2", null);
        mockServer.enqueue(new MockResponse().setResponseCode(400)
                .addHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"error\":\"invalid_grant\",\"error_description\":\"Bad Request\"}"));

        String html2 = service.handleCallback("reused-code", s2.state(), null, null);
        assertTrue(html2.contains("hết hạn") || html2.contains("sử dụng"), "Thông báo phải chỉ rõ code hết hạn/dùng lại: " + html2);
        OAuth2Service.LinkPollResponse poll2 = service.pollLink(s2.pollToken(), 1L);
        assertEquals("FAILED", poll2.status());
        assertEquals("GOOGLE_TOKEN_ERROR", poll2.code());

        // Case C: Missing refresh_token cho hộp thư mới
        User owner = new User(1L, "owner", "owner@example.com", Role.USER);
        when(userRepository.findById(1L)).thenReturn(Optional.of(owner));
        when(userRepository.lockUserById(1L)).thenReturn(Optional.of(owner));
        when(gmailAccountRepository.findByUserIdAndEmailKey(eq(1L), anyString())).thenReturn(Optional.empty());
        when(gmailAccountRepository.countByUserId(1L)).thenReturn(0L);
        when(systemSettingService.getMaxGmailPerUser()).thenReturn(5);

        var s3 = stateStore.generateLinkState(1L, "verifier-3", null);
        mockServer.enqueue(new MockResponse().setResponseCode(200)
                .addHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"tok-3\",\"expires_in\":3600,\"token_type\":\"Bearer\",\"scope\":\"https://mail.google.com/ openid email\"}"));
        mockServer.enqueue(new MockResponse().setResponseCode(200)
                .addHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"email\":\"norefresh@gmail.com\",\"verified_email\":true,\"name\":\"NoRefresh\"}"));
        mockServer.enqueue(new MockResponse().setResponseCode(200)
                .addHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"emailAddress\":\"norefresh@gmail.com\"}"));

        String html3 = service.handleCallback("code-3", s3.state(), null, null);
        assertTrue(html3.contains("Refresh Token") || html3.contains("myaccount.google.com/permissions"));
        OAuth2Service.LinkPollResponse poll3 = service.pollLink(s3.pollToken(), 1L);
        assertEquals("FAILED", poll3.status());
        assertEquals("MISSING_REFRESH_TOKEN", poll3.code());
    }

    @Test
    @DisplayName("M06-REG-06: OAuth2ServiceImpl không bao giờ ghi code, state, access_token, refresh_token hay client_secret ra log")
    void oauth2ServiceNeverLogsCodeStateOrTokens() {
        Logger logger = (Logger) LoggerFactory.getLogger(OAuth2ServiceImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            when(systemSettingService.isOAuth2LinkEnabled()).thenReturn(true);
            when(systemSettingService.getMaxGmailPerUser()).thenReturn(5);
            when(gmailAccountRepository.countByUserId(1L)).thenReturn(0L);

            var auth = service.getAuthorizeUrl(1L);
            String state = auth.authorizeUrl().replaceAll(".*state=([^&]+).*", "$1");

            String secretCode = "4/0AY0e-g7-SECRET-CODE-CANARY";
            String secretAccess = "ya29.SECRET-ACCESS-TOKEN-CANARY";
            String secretRefresh = "1//SECRET-REFRESH-TOKEN-CANARY";

            mockServer.enqueue(new MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                    .setBody("{\"access_token\":\"" + secretAccess + "\",\"refresh_token\":\"" + secretRefresh + "\",\"expires_in\":3600,\"token_type\":\"Bearer\",\"scope\":\"openid email\"}"));
            service.handleCallback(secretCode, state, null, null);

            for (ILoggingEvent event : appender.list) {
                String msg = event.getFormattedMessage();
                assertFalse(msg.contains(state), "Log lộ state!");
                assertFalse(msg.contains(secretCode), "Log lộ authorization code!");
                assertFalse(msg.contains(secretAccess), "Log lộ access_token!");
                assertFalse(msg.contains(secretRefresh), "Log lộ refresh_token!");
                assertFalse(msg.contains("synthetic-client-secret-999"), "Log lộ client_secret!");
            }
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    @DisplayName("M06-REG-07: accountLocks dùng mảng ReentrantLock cố định (không rò rỉ bộ nhớ và không ghim Virtual Thread)")
    void accountLocksUsesFixedReentrantLockArray() throws Exception {
        Field locksField = OAuth2ServiceImpl.class.getDeclaredField("accountLocks");
        locksField.setAccessible(true);
        Object value = locksField.get(service);
        assertInstanceOf(ReentrantLock[].class, value,
                "accountLocks phải là ReentrantLock[] cố định để tránh memory leak và tránh virtual thread pinning");
        assertEquals(256, ((ReentrantLock[]) value).length);
    }
}

