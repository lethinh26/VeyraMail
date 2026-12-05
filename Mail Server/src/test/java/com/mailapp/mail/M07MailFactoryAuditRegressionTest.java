package com.mailapp.mail;

import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetup;
import com.icegreen.greenmail.util.ServerSetupTest;
import com.mailapp.exception.AppException;
import com.mailapp.exception.MailNetworkException;
import com.mailapp.exception.ReauthRequiredException;
import com.mailapp.mail.config.MailConnectionProperties;
import com.mailapp.mail.folder.FolderCountReader;
import com.mailapp.mail.folder.GmailFolderResolver;
import com.mailapp.mail.model.ConnectionTestResult;
import com.mailapp.mail.model.MailCredentials;
import com.mailapp.mail.service.MailServiceImpl;
import com.mailapp.model.AccountStatus;
import com.mailapp.model.AuthType;
import com.mailapp.model.GmailAccount;
import com.mailapp.security.AesCipher;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Folder;
import jakarta.mail.Store;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.slf4j.MDC;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Bộ test hồi quy kiểm toán Module M07 (MailConnectionFactory, limits, MDC, SMTP 550/552/554, [UNAVAILABLE], i18n folder).
 */
class M07MailFactoryAuditRegressionTest {

    @RegisterExtension
    static GreenMailExtension greenMail = new GreenMailExtension(new ServerSetup[]{ServerSetupTest.IMAPS, ServerSetupTest.SMTP})
            .withConfiguration(GreenMailConfiguration.aConfig().withUser("m07audit@localhost.local", "abcd1234efgh5678"))
            .withPerMethodLifecycle(false);

    private MailConnectionProperties props;
    private SimpleMeterRegistry meterRegistry;
    private AesCipher aesCipher;
    private DefaultMailConnectionFactory factory;

    private static final String KEY_OLD = Base64.getEncoder().encodeToString("01234567890123456789012345678901".getBytes(StandardCharsets.UTF_8));
    private static final String KEY_NEW = Base64.getEncoder().encodeToString("ABCDEFGHIJKLMNOPQRSTUVWXYZ012345".getBytes(StandardCharsets.UTF_8));

    @BeforeEach
    void setUp() {
        MDC.clear();
        props = new MailConnectionProperties();
        props.setImapHost("127.0.0.1");
        props.setImapPort(greenMail.getImaps().getPort());
        props.setSmtpHost("127.0.0.1");
        props.setSmtpPort(greenMail.getSmtp().getPort());
        props.setLocalTestTransport(true);
        props.setPoolEnabled(false);
        props.setRetryEnabled(false);

        meterRegistry = new SimpleMeterRegistry();
        aesCipher = new AesCipher(KEY_NEW);
        factory = new DefaultMailConnectionFactory(props, aesCipher, mock(AccessTokenProvider.class), meterRegistry);
    }

    @Test
    @DisplayName("M07-REG-01: MDC correlationId phải được dọn sạch trong finally, không rò rỉ sang request khác")
    void mdcCorrelationIdIsCleanedInFinallyWithoutLeaking() {
        MDC.clear();
        MailCredentials creds = MailCredentials.ofAppPassword("m07audit@localhost.local", "abcd1234efgh5678");

        try (ImapConnection conn = factory.openImap(creds)) {
            assertTrue(conn.isConnected());
        }
        assertNull(MDC.get("correlationId"), "MDC correlationId không được rò rỉ sau khi openImap hoàn tất");

        // Khi testImap chạy cũng không được rò MDC
        ConnectionTestResult res = factory.testImap(creds);
        assertTrue(res.isSuccessful());
        assertNull(MDC.get("correlationId"), "MDC correlationId không được rò rỉ sau khi testImap hoàn tất");

        // Khi caller bên ngoài đã đặt correlationId thì phải giữ nguyên không bị xóa nhầm
        MDC.put("correlationId", "outer-req-42");
        try {
            try (ImapConnection conn = factory.openImap(creds)) {
                assertTrue(conn.isConnected());
            }
            assertEquals("outer-req-42", MDC.get("correlationId"));
        } finally {
            MDC.clear();
        }
    }

    @Test
    @DisplayName("M07-REG-02: Lỗi tạm thời [UNAVAILABLE] của Gmail phải map sang MailNetworkException, KHÔNG đánh NEEDS_REAUTH")
    void unavailableGmailErrorMappedAsTemporaryNetworkNotAuthFailure() throws Exception {
        Method mapException = DefaultMailConnectionFactory.class.getDeclaredMethod("mapException", Exception.class, AuthType.class);
        mapException.setAccessible(true);

        AuthenticationFailedException unavailable = new AuthenticationFailedException("[UNAVAILABLE] Temporary System Problem");
        Object mappedOAuth = mapException.invoke(factory, unavailable, AuthType.OAUTH2);
        assertInstanceOf(MailNetworkException.class, mappedOAuth,
                "[UNAVAILABLE] trên OAuth2 phải là MailNetworkException tạm thời, không được là ReauthRequiredException!");

        Object mappedAppPass = mapException.invoke(factory, unavailable, AuthType.APP_PASSWORD);
        assertInstanceOf(MailNetworkException.class, mappedAppPass,
                "[UNAVAILABLE] trên App Password phải là MailNetworkException tạm thời!");
    }

    @Test
    @DisplayName("M07-REG-03: App Password chứa ký tự không phải ASCII bị từ chối rõ ràng bằng tiếng Việt; ofAppPassword tự bỏ khoảng trắng")
    void appPasswordNonAsciiRejectedAndSpacesStripped() {
        MailCredentials stripped = MailCredentials.ofAppPassword("m07audit@localhost.local", "abcd 1234 efgh 5678");
        assertEquals("abcd1234efgh5678", stripped.secret(), "ofAppPassword phải bỏ khoảng trắng trong App Password 16 ký tự");

        ConnectionTestResult nonAscii = factory.testImap("m07audit@localhost.local", "mật khẩu có dấu 16");
        assertFalse(nonAscii.isSuccessful());
        assertEquals(ConnectionTestResult.Status.AUTH_FAILED, nonAscii.status());
        assertTrue(nonAscii.message().toLowerCase().contains("ascii") || nonAscii.message().toLowerCase().contains("không dấu"),
                "Thông báo phải hướng dẫn rõ App Password chỉ gồm ký tự ASCII không dấu, thực tế: " + nonAscii.message());
    }

    @Test
    @DisplayName("M07-REG-04: Giải mã App Password lỗi do đổi AES_KEY phải ném ReauthRequiredException (422), không nổ 500")
    void appPasswordAesDecryptFailureReturnsReauthRequiredNot500() {
        AesCipher oldCipher = new AesCipher(KEY_OLD);
        GmailAccount account = new GmailAccount();
        account.setId(88L);
        account.setEmail("m07audit@localhost.local");
        account.setAuthType(AuthType.APP_PASSWORD);
        account.setStatus(AccountStatus.ACTIVE);
        account.setAppPasswordEncrypted(oldCipher.encrypt("abcd1234efgh5678"));

        ReauthRequiredException ex = assertThrows(ReauthRequiredException.class,
                () -> MailCredentials.forMethod(account, AuthType.APP_PASSWORD, aesCipher, null));
        assertFalse(ex.getMessage().contains("abcd1234efgh5678"));
    }

    @Test
    @DisplayName("M07-REG-05: Giới hạn đồng thời IMAP theo tài khoản (Semaphore) chặn khi vượt ngưỡng và giải phóng khi close()")
    void perAccountImapSemaphoreLimitsConcurrentConnectionsAndReleasesOnClose() throws Exception {
        // Kiểm tra cấu hình giới hạn đồng thời tồn tại trên MailConnectionProperties
        Method setMax = MailConnectionProperties.class.getMethod("setImapMaxConcurrentPerAccount", int.class);
        Method setTimeout = MailConnectionProperties.class.getMethod("setImapAcquireTimeoutMs", long.class);
        setMax.invoke(props, 2);
        setTimeout.invoke(props, 250L);

        DefaultMailConnectionFactory boundedFactory = new DefaultMailConnectionFactory(
                props, aesCipher, mock(AccessTokenProvider.class), meterRegistry);
        MailCredentials creds = MailCredentials.ofAppPassword("m07audit@localhost.local", "abcd1234efgh5678");

        ImapConnection c1 = boundedFactory.openImap(creds);
        ImapConnection c2 = boundedFactory.openImap(creds);
        try {
            assertTrue(c1.isConnected());
            assertTrue(c2.isConnected());

            // Kết nối thứ 3 phải bị chặn do vượt giới hạn đồng thời 2
            MailNetworkException ex = assertThrows(MailNetworkException.class, () -> boundedFactory.openImap(creds));
            assertTrue(ex.getMessage().toLowerCase().contains("đồng thời") || ex.getMessage().toLowerCase().contains("giới hạn"),
                    "Thông báo phải nêu rõ giới hạn kết nối IMAP đồng thời: " + ex.getMessage());

            // Đóng c1 -> giải phóng permit -> kết nối thứ 3 mở thành công ngay
            c1.close();
            try (ImapConnection c3 = boundedFactory.openImap(creds)) {
                assertTrue(c3.isConnected());
            }
        } finally {
            c1.close();
            c2.close();
            boundedFactory.shutdownPool();
        }
    }

    @Test
    @DisplayName("M07-REG-06: FolderCountReader phải khôi phục cờ interrupt của luồng khi bị InterruptedException")
    void folderCountReaderRestoresInterruptFlagWhenInterrupted() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch never = new CountDownLatch(1);
        Thread caller = new Thread(() -> {
            FolderCountReader.readAll(1, List.of("INBOX"), batch -> {
                started.countDown();
                never.await();
                return Map.of();
            });
            // Sau khi readAll trả về vì bị interrupt, cờ interrupted của caller PHẢI được giữ nguyên là true
            if (!Thread.currentThread().isInterrupted()) {
                throw new AssertionError("Interrupted flag bị nuốt mất bởi FolderCountReader!");
            }
        });
        AtomicInteger failure = new AtomicInteger(0);
        caller.setUncaughtExceptionHandler((t, e) -> failure.incrementAndGet());
        caller.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        caller.interrupt();
        caller.join(5000);
        assertFalse(caller.isAlive(), "Luồng caller phải dừng kịp thời khi bị interrupt");
        assertEquals(0, failure.get(), "FolderCountReader phải khôi phục Thread.currentThread().interrupt()");
    }

    @Test
    @DisplayName("M07-REG-07: GmailFolderResolver hỗ trợ tài khoản ngôn ngữ khác (Nhật/Đức/Pháp/[Google Mail]) khi thiếu thuộc tính \\Trash")
    void gmailFolderResolverHandlesOtherLocalesWithoutTrashAttribute() throws Exception {
        GmailFolderResolver resolver = new GmailFolderResolver();
        Store store = mock(Store.class);

        Folder jpTrash = mock(Folder.class);
        when(jpTrash.getFullName()).thenReturn("[Gmail]/ゴミ箱");
        when(jpTrash.exists()).thenReturn(true);

        Folder resolvedJp = resolver.resolve(store, new Folder[]{jpTrash}, GmailFolderResolver.SpecialFolder.TRASH);
        assertSame(jpTrash, resolvedJp);
        // Phải khớp trực tiếp từ allFolders prefetched mà không phát thêm lệnh mạng store.getFolder(...)
        verify(store, never()).getFolder(anyString());

        Folder deTrash = mock(Folder.class);
        when(deTrash.getFullName()).thenReturn("[Google Mail]/Papierkorb");
        when(deTrash.exists()).thenReturn(true);

        Folder resolvedDe = resolver.resolve(store, new Folder[]{deTrash}, GmailFolderResolver.SpecialFolder.TRASH);
        assertSame(deTrash, resolvedDe);
    }

    @Test
    @DisplayName("M07-REG-08: Lỗi SMTP 550 daily limit / 552 size / 554 spam trả thông báo tiếng Việt thân thiện")
    void smtpQuotaAndPolicyErrorsMappedToFriendlyVietnamese() throws Exception {
        Method classify = MailServiceImpl.class.getDeclaredMethod("classifySmtpSendFailure", SMTPSendFailedException.class);
        classify.setAccessible(true);

        SMTPSendFailedException dailyLimit = new SMTPSendFailedException(
                "DATA", 550, "550 5.4.5 Daily user sending limit exceeded", null, null, null, null);
        AppException ex550 = (AppException) classify.invoke(null, dailyLimit);
        assertNotNull(ex550);
        assertEquals(429, ex550.getStatus().value());
        assertEquals("SMTP_DAILY_LIMIT_EXCEEDED", ex550.getCode());

        SMTPSendFailedException tooBig = new SMTPSendFailedException(
                "DATA", 552, "552 5.2.3 Message size exceeds fixed maximum message size", null, null, null, null);
        AppException ex552 = (AppException) classify.invoke(null, tooBig);
        assertNotNull(ex552);
        assertEquals(413, ex552.getStatus().value());

        SMTPSendFailedException policy = new SMTPSendFailedException(
                "DATA", 554, "554 5.7.1 Message rejected by spam policy", null, null, null, null);
        AppException ex554 = (AppException) classify.invoke(null, policy);
        assertNotNull(ex554);
        assertEquals(422, ex554.getStatus().value());
        assertEquals("SMTP_REJECTED", ex554.getCode());
    }

    @Test
    @DisplayName("M07-REG-09: Thẻ Micrometer không bao giờ chứa địa chỉ email (tránh bùng nổ cardinality) & chạy song song Virtual Threads")
    void micrometerTagsNeverContainEmailAndVirtualThreadsRunConcurrently() throws Exception {
        MailCredentials creds = MailCredentials.ofAppPassword("m07audit@localhost.local", "abcd1234efgh5678");
        try (var vexec = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> futures = List.of(
                    vexec.submit(() -> { try (ImapConnection c = factory.openImap(creds)) { return c.isConnected(); } }),
                    vexec.submit(() -> { try (ImapConnection c = factory.openImap(creds)) { return c.isConnected(); } }),
                    vexec.submit(() -> { try (ImapConnection c = factory.openImap(creds)) { return c.isConnected(); } }),
                    vexec.submit(() -> { try (ImapConnection c = factory.openImap(creds)) { return c.isConnected(); } })
            );
            for (Future<Boolean> f : futures) {
                assertTrue(f.get(15, TimeUnit.SECONDS));
            }
        }

        Meter timer = meterRegistry.find("mail.connection.open").meter();
        assertNotNull(timer, "Metric mail.connection.open phải được ghi nhận");
        timer.getId().getTags().forEach(tag -> {
            assertFalse(tag.getKey().toLowerCase().contains("email"), "Tag key không được chứa email: " + tag);
            assertFalse(tag.getValue().contains("@"), "Tag value không được chứa địa chỉ email: " + tag);
        });
    }

    @Test
    @DisplayName("M07-REG-10: Token OAuth2 hết hạn giữa chừng lúc connect() tự evict cache và refresh đúng 1 lần trước khi đánh NEEDS_REAUTH")
    void midFlightExpiredOAuthTokenRefreshesOnceBeforeNeedsReauth() throws Exception {
        AccessTokenProvider provider = mock(AccessTokenProvider.class);
        GmailAccount account = new GmailAccount();
        account.setId(91L);
        account.setEmail("m07audit@localhost.local");
        account.setAuthType(AuthType.OAUTH2);
        account.setStatus(AccountStatus.ACTIVE);
        account.setRefreshTokenEncrypted(aesCipher.encrypt("ref-token"));

        when(provider.getValidAccessToken(account))
                .thenReturn("expired-access-token")
                .thenReturn("fresh-access-token");

        DefaultMailConnectionFactory testFactory = new DefaultMailConnectionFactory(props, aesCipher, provider, meterRegistry);
        Method execFallback = DefaultMailConnectionFactory.class.getDeclaredMethod(
                "executeWithFallback", GmailAccount.class, java.util.function.Function.class);
        execFallback.setAccessible(true);

        AtomicInteger attempts = new AtomicInteger(0);
        ImapConnection dummyConn = mock(ImapConnection.class);
        java.util.function.Function<MailCredentials, ImapConnection> opener = creds -> {
            int n = attempts.incrementAndGet();
            if (n == 1 && "expired-access-token".equals(creds.secret())) {
                throw new ReauthRequiredException("Access token expired mid-flight");
            }
            assertEquals("fresh-access-token", creds.secret());
            return dummyConn;
        };

        Object result = execFallback.invoke(testFactory, account, opener);
        assertSame(dummyConn, result);
        assertEquals(2, attempts.get());
        assertEquals(AccountStatus.ACTIVE, account.getStatus(), "Không được đánh NEEDS_REAUTH khi refresh thành công");
        verify(provider, times(1)).invalidateToken(account);
        verify(provider, times(2)).getValidAccessToken(account);
    }
}

