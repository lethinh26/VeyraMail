import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Crypt32Util;
import com.sun.jna.platform.win32.WinCrypt;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Native smoke test of the linked Windows runtime and distributed JNA libraries. */
class VerifyPackagedDpapi {
    public static void main(String[] args) {
        if (!Platform.isWindows() || ModuleLayer.boot().findModule("jdk.unsupported").isEmpty()) {
            throw new IllegalStateException("Missing Windows runtime or jdk.unsupported");
        }
        byte[] plain = "VeyraMail packaging fixture".getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = Crypt32Util.cryptProtectData(plain, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN);
        if (encrypted.length == 0 || Arrays.equals(plain, encrypted)) {
            throw new IllegalStateException("DPAPI protection failed");
        }
        byte[] decrypted = Crypt32Util.cryptUnprotectData(encrypted, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN);
        if (!Arrays.equals(plain, decrypted)) {
            throw new IllegalStateException("DPAPI round trip failed");
        }
        System.out.println("Verified packaged runtime, JNA and Windows DPAPI protection.");
    }
}
