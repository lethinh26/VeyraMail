import com.mailapp.client.net.ApiClient;
import com.mailapp.client.util.ClientConfig;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

/** Runs against the assembled distribution, not Gradle's development classes. */
class VerifyReleaseConfig {
    public static void main(String[] args) throws Exception {
        ClientConfig config = ClientConfig.getInstance();
        if (!args[0].equals(config.getServerUrl())) {
            throw new IllegalStateException("Packaged default server URL mismatch");
        }
        try (InputStream certificate = config.openServerCertificate(null)) {
            if (certificate == null || !MessageDigest.isEqual(
                    certificate.readAllBytes(), Files.readAllBytes(Path.of(args[1])))) {
                throw new IllegalStateException("Packaged public certificate mismatch");
            }
        }
        ApiClient client = new ApiClient();
        if (!args[0].equals(client.getBaseUrl())) {
            throw new IllegalStateException("API client did not use packaged endpoint");
        }
        System.out.println("Verified release URL, certificate pin and TLS client initialization.");
    }
}
