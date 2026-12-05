package com.mailapp.oauth2;

import com.mailapp.config.GoogleOAuthConfig;
import com.mailapp.dto.AuthorizeUrlResponse;
import com.mailapp.exception.AppException;
import com.mailapp.exception.ReauthRequiredException;
import com.mailapp.model.AccountStatus;
import com.mailapp.model.AuthType;
import com.mailapp.model.GmailAccount;
import com.mailapp.model.LinkIntent;
import com.mailapp.repository.GmailAccountRepository;
import com.mailapp.repository.UserRepository;
import com.mailapp.security.AesCipher;
import com.mailapp.service.AuditLogService;
import com.mailapp.service.SystemSettingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OAuth2ServiceTest {

    @Mock
    private GoogleOAuthConfig oAuthConfig;

    @Mock
    private OAuth2StateStore stateStore;

    @Mock
    private GmailAccountRepository gmailAccountRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private SystemSettingService systemSettingService;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private AesCipher aesCipher;

    @Mock
    private RestClient restClient;

    private OAuth2ServiceImpl oauth2Service;

    @BeforeEach
    void setUp() {
        oauth2Service = new OAuth2ServiceImpl(
                oAuthConfig,
                stateStore,
                gmailAccountRepository,
                userRepository,
                systemSettingService,
                auditLogService,
                aesCipher,
                restClient
        );
    }

    @Test
    @DisplayName("getAuthorizeUrl thành công sinh URL chứa client_id, redirect_uri, offline, consent, state và PKCE S256")
    void testGetAuthorizeUrlSuccess() {
        Long userId = 1L;
        when(systemSettingService.isOAuth2LinkEnabled()).thenReturn(true);
        when(systemSettingService.getMaxGmailPerUser()).thenReturn(5);
        when(gmailAccountRepository.countByUserId(userId)).thenReturn(1L);

        when(stateStore.generateLinkState(eq(userId), anyString(), isNull(), eq(LinkIntent.CREATE)))
                .thenReturn(new OAuth2StateStore.LinkStatePair("mock-state-12345", "mock-poll-token"));
        when(oAuthConfig.getClientId()).thenReturn("my-client-id.apps.googleusercontent.com");
        when(oAuthConfig.getRedirectUri()).thenReturn("https://localhost:8443/api/oauth2/callback");
        when(oAuthConfig.getAuthUrl()).thenReturn("https://accounts.google.com/o/oauth2/v2/auth");

        AuthorizeUrlResponse response = oauth2Service.getAuthorizeUrl(userId);

        assertNotNull(response);
        assertEquals("mock-poll-token", response.pollToken());
        String url = response.authorizeUrl();
        assertTrue(url.contains("https://accounts.google.com/o/oauth2/v2/auth"));
        assertTrue(url.contains("client_id=my-client-id.apps.googleusercontent.com"));
        assertTrue(url.contains("access_type=offline"));
        assertTrue(url.contains("prompt=consent"));
        assertTrue(url.contains("state=mock-state-12345"));
        assertTrue(url.contains("code_challenge="));
        assertTrue(url.contains("code_challenge_method=S256"));
    }

    @Test
    @DisplayName("getAuthorizeUrl ném FEATURE_DISABLED khi Admin tắt tính năng liên kết OAuth2")
    void testGetAuthorizeUrlFeatureDisabled() {
        when(systemSettingService.isOAuth2LinkEnabled()).thenReturn(false);

        AppException ex = assertThrows(AppException.class, () -> oauth2Service.getAuthorizeUrl(1L));
        assertEquals("FEATURE_DISABLED", ex.getCode());
    }

    @Test
    @DisplayName("getAuthorizeUrl ném GMAIL_LIMIT_REACHED khi user đã đạt số lượng Gmail tối đa")
    void testGetAuthorizeUrlLimitReached() {
        Long userId = 1L;
        when(systemSettingService.isOAuth2LinkEnabled()).thenReturn(true);
        when(systemSettingService.getMaxGmailPerUser()).thenReturn(3);
        when(gmailAccountRepository.countByUserId(userId)).thenReturn(3L);

        AppException ex = assertThrows(AppException.class, () -> oauth2Service.getAuthorizeUrl(userId));
        assertEquals("GMAIL_LIMIT_REACHED", ex.getCode());
    }

    @Test
    @DisplayName("handleCallback trả về trang HTML lỗi khi state không hợp lệ hoặc đã hết hạn")
    void testHandleCallbackInvalidState() throws Exception {
        when(stateStore.validateAndConsumeState("invalid-state")).thenReturn(java.util.Optional.empty());

        String html = oauth2Service.handleCallback("auth-code-123", "invalid-state");

        assertNotNull(html);
        assertTrue(html.contains("Liên kết thất bại"));
        assertTrue(html.contains("không hợp lệ, đã hết hạn hoặc đã được sử dụng"));
        var document = org.jsoup.Jsoup.parse(html);
        assertEquals("vi", document.selectFirst("html").attr("lang"));
        assertEquals("Liên kết thất bại", document.selectFirst("main h1#result-title").text());
        assertNotNull(document.selectFirst(".status-icon.failure"));
        assertTrue(document.select(".account").isEmpty());
        assertTrue(document.selectFirst("footer").text().contains("quay lại ứng dụng Veyra Mail"));
        assertFalse(html.toLowerCase(java.util.Locale.ROOT).contains("gradient"));
        assertFalse(html.contains("backdrop-filter"));
        assertFalse(html.contains("SECURE MAIL"));
        writeCallbackPreview("failure.html", oauth2Service.handleCallback(null, null, "access_denied", null));
    }

    @Test
    void callbackSuccessUsesSameSimpleLayoutWithMaskedAccountAndEscapedMessage() throws Exception {
        var render = OAuth2ServiceImpl.class.getDeclaredMethod(
                "renderHtmlResult", boolean.class, String.class, String.class, String.class);
        render.setAccessible(true);
        String html = (String) render.invoke(oauth2Service, true, "Liên kết thành công",
                "example-user@example.test", "Đã cấp quyền truy cập. <script>fixture</script> 100%");
        var document = org.jsoup.Jsoup.parse(html);
        assertEquals("Liên kết thành công", document.selectFirst("main h1").text());
        assertNotNull(document.selectFirst(".status-icon.success"));
        assertEquals(com.mailapp.mail.model.MailCredentials.maskEmail("example-user@example.test"),
                document.selectFirst(".account-value").text());
        assertFalse(html.contains("example-user@example.test"));
        assertEquals("Đã cấp quyền truy cập. <script>fixture</script> 100%",
                document.selectFirst(".message").text());
        assertTrue(document.select("script, iframe, img, link[rel=stylesheet]").isEmpty());
        assertFalse(html.toLowerCase(java.util.Locale.ROOT).contains("gradient"));
        assertTrue(document.selectFirst("style").data().contains("width: 100%;"));
        writeCallbackPreview("success.html", (String) render.invoke(oauth2Service, true, "Liên kết thành công",
                "example-user@example.test", "Tài khoản Gmail đã được liên kết thành công."));
    }

    /** Opt-in local preview; both documents are generated by the real renderer with fixture data. */
    private static void writeCallbackPreview(String name, String html) throws java.io.IOException {
        if (!"1".equals(System.getenv("MAILAPP_CALLBACK_PREVIEW"))) return;
        var directory = java.nio.file.Path.of("build", "oauth-callback-preview");
        java.nio.file.Files.createDirectories(directory);
        java.nio.file.Files.writeString(directory.resolve(name), html, java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("getFreshAccessToken ném ReauthRequiredException khi refreshToken rỗng")
    void testGetFreshAccessTokenMissingRefreshToken() {
        GmailAccount account = new GmailAccount();
        account.setId(1L);
        account.setEmail("test@gmail.com");
        account.setAuthType(AuthType.OAUTH2);
        account.setRefreshTokenEncrypted("enc-token");

        when(aesCipher.decrypt("enc-token")).thenReturn("");

        assertThrows(ReauthRequiredException.class, () -> oauth2Service.getFreshAccessToken(account));
        assertEquals(AccountStatus.NEEDS_REAUTH, account.getStatus());
        verify(gmailAccountRepository).save(account);
    }

    @Test
    @DisplayName("Chống SSRF: chỉ chấp nhận URL ảnh đại diện HTTPS từ host googleusercontent.com hợp lệ")
    void testTrustedGoogleAvatarUrlAllowlist() {
        assertTrue(OAuth2ServiceImpl.isTrustedGoogleAvatarUrl("https://lh3.googleusercontent.com/a/ACg8ocSamplePhoto=s96-c"));
        assertTrue(OAuth2ServiceImpl.isTrustedGoogleAvatarUrl("https://lh5.googleusercontent.com/photo.jpg"));
        assertFalse(OAuth2ServiceImpl.isTrustedGoogleAvatarUrl("http://lh3.googleusercontent.com/a/plain-http"));
        assertFalse(OAuth2ServiceImpl.isTrustedGoogleAvatarUrl("https://169.254.169.254/latest/meta-data/"));
        assertFalse(OAuth2ServiceImpl.isTrustedGoogleAvatarUrl("https://evil.com/lh3.googleusercontent.com/pic.jpg"));
        assertFalse(OAuth2ServiceImpl.isTrustedGoogleAvatarUrl("file:///etc/passwd"));
    }
}
