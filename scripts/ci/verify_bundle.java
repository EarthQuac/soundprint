import java.io.OutputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.util.HexFormat;
import java.util.Locale;
import java.util.jar.JarFile;
import java.nio.file.Files;

// Run in Java source-file mode. No private key material is needed for verification.
class VerifyBundle {
    static void requirePin(byte[] der, String algorithm, String expected) throws Exception {
        String actual = HexFormat.ofDelimiter(":").withUpperCase().formatHex(
            MessageDigest.getInstance(algorithm).digest(der));
        if (!actual.equals(expected.toUpperCase(Locale.ROOT))) {
            throw new SecurityException(algorithm + " certificate mismatch");
        }
        System.out.println("Verified " + algorithm + " " + actual);
    }
    public static void main(String[] args) throws Exception {
        if (args.length != 4) throw new IllegalArgumentException("bundle, app cert, app SHA-256, upload SHA-256 required");
        try (var input = Files.newInputStream(Path.of(args[1]))) {
            var appCert = CertificateFactory.getInstance("X.509").generateCertificate(input);
            requirePin(appCert.getEncoded(), "SHA-1", "D0:19:A8:98:B3:4F:C9:45:84:4E:15:CB:D5:D0:6D:C4:A9:6F:DD:CB");
            requirePin(appCert.getEncoded(), "SHA-256", args[2]);
        }
        try (var jar = new JarFile(args[0], true)) {
            var seen = new java.util.HashSet<String>();
            var entries = jar.entries();
            byte[] signer = null;
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (!seen.add(name)) throw new SecurityException("Duplicate bundle entry");
                if (entry.isDirectory() || name.toUpperCase(Locale.ROOT).matches(
                        "META-INF/(MANIFEST\\.MF|[^/]+\\.(SF|RSA|DSA|EC)|SIG-[^/]+)")) continue;
                try (var stream = jar.getInputStream(entry)) { stream.transferTo(OutputStream.nullOutputStream()); }
                var signers = entry.getCodeSigners();
                if (signers == null || signers.length != 1) throw new SecurityException("Unsigned or multi-signed entry");
                byte[] cert = signers[0].getSignerCertPath().getCertificates().get(0).getEncoded();
                if (signer == null) { requirePin(cert, "SHA-256", args[3]); signer = cert; }
                if (!java.util.Arrays.equals(signer, cert)) throw new SecurityException("Inconsistent upload signer");
            }
            if (signer == null || !seen.contains("base/manifest/AndroidManifest.xml") || !seen.contains("BundleConfig.pb"))
                throw new SecurityException("Invalid bundle");
        }
    }
}
