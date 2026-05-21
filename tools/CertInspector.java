///usr/bin/env jbang "$0" "$@" ; exit $?
//
// Standalone Java tool. Run with any of:
//
//     java --source 17 tools/CertInspector.java target/pki/client-identity.p12
//     ./tools/CertInspector.java target/pki/client-identity.p12          (if executable)
//
// Default password: "test". Override with a second argument.

import java.io.FileInputStream;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Enumeration;

public class CertInspector {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: CertInspector <p12-path> [password]");
            System.exit(2);
        }
        String path = args[0];
        char[] password = (args.length > 1 ? args[1] : "testtest42").toCharArray();

        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (FileInputStream in = new FileInputStream(path)) {
            ks.load(in, password);
        }

        System.out.println();
        System.out.println("Inspecting: " + path);
        System.out.println("==================================================");

        Enumeration<String> aliases = ks.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            System.out.println("Alias:     " + alias);

            X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
            if (cert == null) {
                System.out.println("(no certificate for this alias)");
                System.out.println("--------------------------------------------------");
                continue;
            }

            System.out.println("Subject:   " + cert.getSubjectX500Principal().getName());
            System.out.println("Issuer:    " + cert.getIssuerX500Principal().getName());
            System.out.println("Serial:    " + cert.getSerialNumber().toString(16));
            System.out.println("NotBefore: " + cert.getNotBefore().toInstant());
            System.out.println("NotAfter:  " + cert.getNotAfter().toInstant());

            Duration remaining = Duration.between(Instant.now(), cert.getNotAfter().toInstant());
            if (remaining.isNegative()) {
                System.out.println("Remaining: EXPIRED (" + (-remaining.toSeconds()) + "s ago)");
            } else {
                long days = remaining.toDays();
                long hours = remaining.toHoursPart();
                long mins = remaining.toMinutesPart();
                long secs = remaining.toSecondsPart();
                System.out.printf("Remaining: %dd %02dh %02dm %02ds%n", days, hours, mins, secs);
            }
            System.out.println("--------------------------------------------------");
        }
    }
}
