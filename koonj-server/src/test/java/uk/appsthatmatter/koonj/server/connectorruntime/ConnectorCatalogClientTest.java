package uk.appsthatmatter.koonj.server.connectorruntime;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.storage.connector.bundle.BundleException;
import uk.appsthatmatter.storage.connector.bundle.signing.Hashes;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Catalog reads and downloads against a local HTTPS server that redirects like GitHub release downloads. */
class ConnectorCatalogClientTest {
    private static final byte[] BUNDLE = "bundle bytes".getBytes(StandardCharsets.UTF_8);
    @TempDir Path work;
    private HttpsServer server;
    private SSLContext tls;
    private String base;
    private final Map<String, String> redirects = new ConcurrentHashMap<>();

    @BeforeEach
    void start() throws Exception {
        Path store = work.resolve("tls.p12");
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "test", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-validity", "1", "-storetype", "PKCS12",
                "-keystore", store.toString(), "-storepass", "changeit", "-keypass", "changeit")
                .redirectErrorStream(true).start();
        keytool.getInputStream().readAllBytes();
        assertThat(keytool.waitFor()).isZero();
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(store)) {
            keys.load(in, "changeit".toCharArray());
        }
        var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys, "changeit".toCharArray());
        var trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(keys);
        tls = SSLContext.getInstance("TLS");
        tls.init(keyManagers.getKeyManagers(), trustManagers.getTrustManagers(), null);

        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        base = "https://localhost:" + server.getAddress().getPort();
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String target = redirects.get(path);
        if (target != null) {
            exchange.getResponseHeaders().add("Location", target);
            exchange.sendResponseHeaders(302, -1);
        } else if (path.equals("/catalog.json")) {
            reply(exchange, catalog().getBytes(StandardCharsets.UTF_8));
        } else if (path.equals("/assets/s3-1.0.0.connector.zip")) {
            reply(exchange, BUNDLE);
        } else {
            exchange.sendResponseHeaders(404, -1);
        }
        exchange.close();
    }

    private static void reply(HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    private String catalog() {
        return """
                {"format": 1, "generatedAt": "2026-12-11T00:00:00Z", "connectors": [{"id": "s3", "version": "1.0.0",
                 "apiVersion": "1.1", "displayName": "S3", "url": "%s/releases/download/v1.0.0/s3-1.0.0.connector.zip",
                 "sha256": "%s", "size": %d, "signerKeyId": null, "descriptor": {}}]}
                """.formatted(base, Hashes.sha256(BUNDLE), BUNDLE.length);
    }

    private ConnectorCatalogClient client(String allowlist) {
        var settings = new ConnectorRuntimeSettings(base + "/catalog.json", "", true, true,
                work.resolve("cache").toString(), allowlist, false, false);
        return new ConnectorCatalogClient(settings, HttpClient.newBuilder().sslContext(tls)
                .connectTimeout(Duration.ofSeconds(5)));
    }

    @Test
    void followsReleaseRedirectsAndChecksTheDownload() throws Exception {
        // GitHub answers release downloads with a redirect to its asset storage.
        redirects.put("/releases/download/v1.0.0/s3-1.0.0.connector.zip", "/assets/s3-1.0.0.connector.zip");
        var client = client("");
        var entry = client.catalog().orElseThrow().connectors().getFirst();
        assertThat(client.downloadUrl(entry)).isEqualTo(base + "/releases/download/v1.0.0/s3-1.0.0.connector.zip");
        assertThat(client.download(entry)).isEqualTo(BUNDLE);
    }

    @Test
    void refusesRedirectsToPlainHttpOrOutsideTheAllowlist() throws Exception {
        redirects.put("/releases/download/v1.0.0/s3-1.0.0.connector.zip", "http://localhost:1/s3.zip");
        var client = client("");
        var entry = client.catalog().orElseThrow().connectors().getFirst();
        assertThatThrownBy(() -> client.download(entry)).isInstanceOf(BundleException.class).hasMessageContaining("HTTPS");

        redirects.put("/releases/download/v1.0.0/s3-1.0.0.connector.zip",
                base.replace("localhost", "127.0.0.1") + "/assets/s3-1.0.0.connector.zip");
        var restricted = client("localhost");
        var listed = restricted.catalog().orElseThrow().connectors().getFirst();
        assertThatThrownBy(() -> restricted.download(listed)).hasMessageContaining("not in the allowlist");
    }

    @Test
    void stopsRedirectLoops() throws Exception {
        redirects.put("/releases/download/v1.0.0/s3-1.0.0.connector.zip", "/loop");
        redirects.put("/loop", "/releases/download/v1.0.0/s3-1.0.0.connector.zip");
        var client = client("");
        var entry = client.catalog().orElseThrow().connectors().getFirst();
        assertThatThrownBy(() -> client.download(entry)).hasMessageContaining("too many times");
    }
}
