package com.mailapp.client.util;

import com.mailapp.client.model.LoginResponse;
import com.mailapp.client.model.UserDto;
import com.mailapp.client.net.ApiClient;
import com.mailapp.client.net.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class RememberedSessionStoreTest {
    @TempDir Path dir;
    private static final String TOKEN = "fixture-private-token-for-session-persistence";
    private static final String URL = "https://mail.example.test";

    private ApiClient client(String url, int responseStatus, AtomicInteger calls) {
        return new ApiClient(url) {
            @Override public LoginResponse verifyLogin(LoginResponse request) {
                calls.incrementAndGet();
                assertEquals(TOKEN, request.accessToken());
                if (responseStatus != 200) {
                    throw new ApiException(responseStatus,
                            responseStatus == 401 ? "UNAUTHORIZED" : "HTTP_503", "fixture");
                }
                return new LoginResponse(request.accessToken(), "Bearer", 0,
                        new UserDto(42L, "fixture", "Fixture", "fixture@example.test", "USER", false, null));
            }
        };
    }

    @Test void encryptedSessionSurvivesNewStoreAndRequiresServerVerification() throws Exception {
        Path file = dir.resolve("session.dat");
        AtomicInteger calls = new AtomicInteger();
        ApiClient original = client(URL, 200, calls);
        original.setAccessToken(TOKEN);
        assertTrue(new RememberedSessionStore(file).remember(original));
        assertFalse(new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1).contains(TOKEN));

        ApiClient reopened = client(URL, 200, calls);
        var store = new RememberedSessionStore(file);
        assertTrue(store.hasSavedSession(reopened));
        assertEquals(42L, store.restore(reopened).user().id());
        assertEquals(1, calls.get());
        assertNull(reopened.getAccessToken(), "Restore must not publish a token before UI acceptance");
        assertTrue(store.forget());
        assertNull(new RememberedSessionStore(file).restore(reopened));
    }

    @Test void networkFailureRetainsSessionButServerRejectionRemovesIt() throws Exception {
        Path file = dir.resolve("session.dat");
        var store = new RememberedSessionStore(file);
        AtomicInteger calls = new AtomicInteger();
        ApiClient original = client(URL, 200, calls);
        original.setAccessToken(TOKEN);
        assertTrue(store.remember(original));
        assertThrows(ApiException.class, () -> store.restore(client(URL, 503, calls)));
        assertTrue(Files.exists(file));
        assertNull(store.restore(client("https://different.example.test", 200, calls)));
        assertEquals(1, calls.get(), "Do not send a stored credential to another server");
        assertNull(store.restore(client(URL, 401, calls)));
        assertFalse(Files.exists(file));
    }

    @Test void corruptedSessionCannotAuthenticate() throws Exception {
        Path file = dir.resolve("session.dat");
        Files.writeString(file, "not a DPAPI blob");
        var store = new RememberedSessionStore(file);
        AtomicInteger calls = new AtomicInteger();
        assertNull(store.restore(client(URL, 200, calls)));
        assertEquals(0, calls.get());
    }
}
