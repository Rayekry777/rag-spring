import java.io.Console;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.Properties;
import java.util.UUID;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;

/** Interactive development-only bootstrap. Requires the VM database owner credentials. */
public class CreateVmMember {
    public static void main(String[] args) throws Exception {
        boolean admin = args.length == 3 && "--admin".equals(args[2]);
        if ((!admin && args.length != 2) || args[0].isBlank() || args[0].length()>100 ||
                args[1].isBlank() || args[1].length()>50) {
            System.out.println("Usage: CreateVmMember <username> <department> [--admin]");
            return;
        }
        Console console = System.console();
        if (console == null) throw new IllegalStateException("Run in an interactive terminal.");
        var settings = new Properties();
        try (var in = Files.newBufferedReader(Path.of(".env.vm"))) { settings.load(in); }
        String url = settings.getProperty("DB_URL");
        if (url == null || !url.startsWith("jdbc:postgresql://") || !url.endsWith("/rag_java_web_dev"))
            throw new IllegalArgumentException("Development VM database required.");
        char[] first = console.readPassword("Password: ");
        char[] second = console.readPassword("Confirm password: ");
        String encoded;
        try {
            if (first == null || first.length < 12 || !Arrays.equals(first, second) ||
                    StandardCharsets.UTF_8.encode(java.nio.CharBuffer.wrap(first)).remaining()>72)
                throw new IllegalArgumentException("Use matching passwords of at least 12 characters and at most 72 bytes.");
            encoded = PasswordEncoderFactories.createDelegatingPasswordEncoder()
                    .encode(java.nio.CharBuffer.wrap(first));
        } finally {
            if (first!=null) Arrays.fill(first, '\0');
            if (second!=null) Arrays.fill(second, '\0');
        }
        try (var db = DriverManager.getConnection(url, settings.getProperty("DB_USERNAME"),
                settings.getProperty("DB_PASSWORD"));
             var stmt = db.prepareStatement("""
                 INSERT INTO kb_account(id,username,password_hash,department_id,role,enabled)
                 VALUES(?,?,?,?,?,TRUE) ON CONFLICT DO NOTHING
                 """)) {
            long id = (UUID.randomUUID().getMostSignificantBits() & 0x000fffffffffffffL)+1L;
            stmt.setLong(1, id);
            stmt.setString(2, args[0].strip());
            stmt.setString(3, encoded);
            stmt.setString(4, args[1].strip());
            String role = admin ? "ADMIN" : "MEMBER";
            stmt.setString(5, role);
            if (stmt.executeUpdate()==1) console.printf("Created %s %d%n", role, id);
            else console.printf("Account exists. No changes made.%n");
        }
    }
}
