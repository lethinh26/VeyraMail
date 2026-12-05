package com.mailapp.client.util;

import com.mailapp.client.model.LoginResponse;
import com.mailapp.client.net.ApiClient;
import com.mailapp.client.net.ApiException;
import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Crypt32Util;
import com.sun.jna.platform.win32.WinCrypt;

import java.io.*;
import java.nio.file.*;
import java.util.Arrays;

/**
 * One remembered session per Windows profile. DPAPI encrypts the credential
 * for the current Windows user; the preferences file never contains a token.
 * The server URL is inside the protected payload to prevent forwarding a saved
 * credential to another origin. The server still determines token validity.
 */
public final class RememberedSessionStore {
    private static final int VERSION = 1;
    private static final long MAX_BLOB_BYTES = 64 * 1024;
    private final Path file;

    RememberedSessionStore(Path file) {
        this.file = file.toAbsolutePath().normalize();
    }

    private static class Holder {
        static final RememberedSessionStore INSTANCE = new RememberedSessionStore(
                ClientConfig.getInstance().getConfigDirectory().resolve("session.dpapi"));
    }

    public static RememberedSessionStore getInstance() {
        return Holder.INSTANCE;
    }

    public boolean canRemember(ApiClient client) {
        return Platform.isWindows() && !ClientConfig.getInstance().isInsecureMode()
                && client.getBaseUrl().startsWith("https://");
    }

    public synchronized boolean hasSavedSession(ApiClient client) {
        return canRemember(client) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS);
    }

    public synchronized boolean remember(ApiClient client) {
        String token = client.getAccessToken();
        if (!canRemember(client) || token == null || token.isBlank()) {
            forget();
            return false;
        }
        byte[] plain = null;
        Path temporary = null;
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                out.writeInt(VERSION);
                out.writeUTF(client.getBaseUrl());
                out.writeUTF(token);
            }
            plain = bytes.toByteArray();
            byte[] encrypted = Crypt32Util.cryptProtectData(plain, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN);
            if (encrypted.length > MAX_BLOB_BYTES) throw new IOException("Session blob exceeds limit");
            Files.createDirectories(file.getParent());
            temporary = Files.createTempFile(file.getParent(), ".session-", ".tmp");
            Files.write(temporary, encrypted);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException | LinkageError ex) {
            // Never leave an older account selected when the new session could not be stored.
            forget();
            System.err.println("[SESSION] Cannot protect or save the remembered session.");
            return false;
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); } catch (IOException ignored) {}
            }
        }
    }

    /**
     * Restore only after /api/auth/me accepts the token. Network/maintenance errors
     * are propagated without deleting the saved session. No token is published here.
     */
    public LoginResponse restore(ApiClient client) throws IOException, InterruptedException {
        String token = readToken(client);
        if (token == null) return null;
        try {
            return client.verifyLogin(new LoginResponse(token, "Bearer", 0, null));
        } catch (ApiException ex) {
            String code = ex.getCode();
            boolean rejected = ex.getStatusCode() == 401 && "UNAUTHORIZED".equalsIgnoreCase(code)
                    || ex.getStatusCode() == 403 && ("ACCOUNT_DISABLED".equalsIgnoreCase(code)
                    || "ACCOUNT_LOCKED".equalsIgnoreCase(code));
            if (!rejected) throw ex;
            synchronized (this) {
                if (token.equals(readToken(client))) forget();
            }
            return null;
        }
    }

    private synchronized String readToken(ApiClient client) throws IOException {
        if (!hasSavedSession(client)) return null;
        if (Files.size(file) > MAX_BLOB_BYTES) {
            forget();
            return null;
        }
        byte[] encrypted = Files.readAllBytes(file);
        byte[] plain;
        try {
            plain = Crypt32Util.cryptUnprotectData(encrypted, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN);
        } catch (RuntimeException ex) {
            // Corrupted or copied from another Windows profile.
            forget();
            return null;
        } catch (LinkageError ex) {
            throw new IOException("Windows credential protection unavailable");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(plain))) {
            if (in.readInt() != VERSION) return null;
            String server = in.readUTF();
            String token = in.readUTF();
            if (in.available() != 0 || token.isBlank()) return null;
            return client.getBaseUrl().equals(server) ? token : null;
        } catch (IOException ex) {
            forget();
            return null;
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    public synchronized boolean forget() {
        try {
            Files.deleteIfExists(file);
            return true;
        } catch (IOException | SecurityException ex) {
            System.err.println("[SESSION] Cannot remove the remembered session.");
            return false;
        }
    }
}
