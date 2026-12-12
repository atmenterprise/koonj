package uk.appsthatmatter.koonj.server.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.embedded.tomcat.TomcatWebServer;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:server-tls-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
        "koonj.server.tls.enabled=true", "koonj.server.tls.port=0", "koonj.server.tls.reload-interval=100ms"
})
@DirtiesContext
class ServerTlsIntegrationTest {
    @TempDir static Path directory;
    private static Pair first;

    @LocalServerPort int httpPort;
    @Autowired ServletWebServerApplicationContext context;
    @Autowired ObjectMapper json;

    @DynamicPropertySource
    static void certificate(DynamicPropertyRegistry registry) throws Exception {
        first = Pair.create(directory, "RSA");
        first.write(directory);
        registry.add("koonj.server.tls.certificate", () -> directory.resolve("tls.crt").toString());
        registry.add("koonj.server.tls.private-key", () -> directory.resolve("tls.key").toString());
    }

    @Test
    @Timeout(60)
    void servesTheSameApiOnBothPortsAndReloadsRenewedCertificates() throws Exception {
        var tomcat = ((TomcatWebServer) context.getWebServer()).getTomcat();
        var connectors = tomcat.getService().findConnectors();
        assertThat(connectors).hasSize(2);
        int httpsPort = connectors[1].getLocalPort();
        // Both connectors run requests on the same kind of executor (virtual threads).
        assertThat(connectors[1].getProtocolHandler().getExecutor()).hasSameClassAs(connectors[0].getProtocolHandler().getExecutor());

        for (String base : new String[] {"http://localhost:" + httpPort, "https://localhost:" + httpsPort}) {
            assertThat(get(first, base + "/actuator/health").statusCode()).isEqualTo(200);
            assertThat(json.readTree(get(first, base + "/v3/api-docs").body()).path("servers").path(0).path("url").asText())
                    .isEqualTo(base);
            assertThat(get(first, base + "/api/v1/projects").statusCode()).isEqualTo(401);
            assertThat(get(first, base + "/api/v1/projects", "Origin", base).statusCode()).isEqualTo(401);
            assertThat(get(first, base + "/api/v1/projects", "Origin", "https://other.test").statusCode()).isEqualTo(403);
            assertThat(get(first, base + "/unknown").statusCode()).isIn(401, 403);
            assertThat(get(first, base + "/actuator/health").headers().firstValue("Strict-Transport-Security")).isEmpty();
        }
        assertThatThrownBy(() -> handshake(httpsPort, "TLSv1.1")).isInstanceOf(SSLHandshakeException.class);
        assertThat(handshake(httpsPort, "TLSv1.2")).isEqualTo(first.certificate);

        // A half-finished renewal keeps the old certificate.
        var renewed = Pair.create(directory, "EC");
        Files.writeString(directory.resolve("tls.crt"), renewed.certificatePem());
        Thread.sleep(500);
        assertThat(handshake(httpsPort, "TLSv1.3")).isEqualTo(first.certificate);
        Files.writeString(directory.resolve("tls.key"), renewed.keyPem());
        while (!handshake(httpsPort, "TLSv1.3").equals(renewed.certificate)) Thread.sleep(50);
        assertThat(get(renewed, "https://localhost:" + httpsPort + "/actuator/health").statusCode()).isEqualTo(200);
    }

    @Test
    void refusesToStartWithoutAUsableCertificate(@TempDir Path other) throws Exception {
        var pair = Pair.create(other, "RSA");
        pair.write(other);
        String certificate = other.resolve("tls.crt").toString();
        String key = other.resolve("tls.key").toString();
        String stranger = Files.writeString(other.resolve("stranger.key"), Pair.create(other, "RSA").keyPem()).toString();

        assertRejected("", key, "requires KOONJ_SERVER_TLS_CERT");
        assertRejected(other.resolve("missing").toString(), key, "Cannot read KOONJ_SERVER_TLS_CERT");
        assertRejected(key, key, "is not a PEM certificate");
        assertRejected(certificate, certificate, "is not an unencrypted PEM private key");
        assertRejected(certificate, stranger, "does not belong to the first certificate");

        var factory = new TomcatServletWebServerFactory();
        new ServerTlsConfiguration(8443, certificate, key).customize(factory);
        assertThat(factory.getAdditionalTomcatConnectors()).hasSize(1);
    }

    private static void assertRejected(String certificate, String key, String message) {
        assertThatThrownBy(() -> new ServerTlsConfiguration(8443, certificate, key).customize(new TomcatServletWebServerFactory()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(message);
    }

    private static HttpResponse<String> get(Pair trusted, String url, String... headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url));
        if (headers.length > 0) request.headers(headers);
        try (var client = HttpClient.newBuilder().sslContext(trusted.context()).build()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    /** Returns the certificate the server presents, without checking trust. */
    private static X509Certificate handshake(int port, String protocol) throws Exception {
        var context = SSLContext.getInstance("TLS");
        context.init(null, new javax.net.ssl.TrustManager[] {new javax.net.ssl.X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) { }
            @Override public void checkServerTrusted(X509Certificate[] chain, String type) { }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
        try (var socket = (SSLSocket) context.getSocketFactory().createSocket("localhost", port)) {
            socket.setEnabledProtocols(new String[] {protocol});
            socket.startHandshake();
            return (X509Certificate) socket.getSession().getPeerCertificates()[0];
        }
    }

    private record Pair(X509Certificate certificate, byte[] key) {
        static Pair create(Path directory, String algorithm) throws Exception {
            Path store = Files.createTempDirectory(directory, "store").resolve("store.p12");
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                    "-genkeypair", "-alias", "tls", "-keyalg", algorithm, "-dname", "CN=localhost", "-ext", "san=dns:localhost",
                    "-validity", "2", "-storetype", "PKCS12", "-keystore", store.toString(), "-storepass", "changeit")
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes());
            assertThat(process.waitFor()).as(output).isZero();
            var keys = KeyStore.getInstance(store.toFile(), "changeit".toCharArray());
            return new Pair((X509Certificate) keys.getCertificate("tls"), keys.getKey("tls", "changeit".toCharArray()).getEncoded());
        }

        void write(Path directory) throws Exception {
            Files.writeString(directory.resolve("tls.crt"), certificatePem());
            Files.writeString(directory.resolve("tls.key"), keyPem());
        }

        String certificatePem() throws Exception { return pem("CERTIFICATE", certificate.getEncoded()); }
        String keyPem() { return pem("PRIVATE KEY", key); }

        private static String pem(String label, byte[] content) {
            return "-----BEGIN " + label + "-----\n" + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(content)
                    + "\n-----END " + label + "-----\n";
        }

        SSLContext context() throws Exception {
            var trust = KeyStore.getInstance("PKCS12");
            trust.load(null, null);
            trust.setCertificateEntry("tls", certificate);
            var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            managers.init(trust);
            var context = SSLContext.getInstance("TLS");
            context.init(null, managers.getTrustManagers(), null);
            return context;
        }
    }
}
