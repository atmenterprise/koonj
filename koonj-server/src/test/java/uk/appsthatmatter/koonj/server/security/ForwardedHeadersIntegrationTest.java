package uk.appsthatmatter.koonj.server.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.embedded.tomcat.TomcatWebServer;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:forwarded-headers-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
        "koonj.security.allowed-origins=http://koonj.test,https://koonj.test"
})
class ForwardedHeadersIntegrationTest {
    private static final String HSTS = "Strict-Transport-Security";

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired ServletWebServerApplicationContext context;

    @Test
    void reportsTheProtocolAndPortTheClientUsed() throws Exception {
        assertThat(apiUrl()).isEqualTo("http://localhost:" + port);
        assertThat(apiUrl("X-Forwarded-Proto", "https", "X-Forwarded-Port", "443")).isEqualTo("https://localhost");
        assertThat(apiUrl("X-Forwarded-Proto", "https", "X-Forwarded-Port", "8443")).isEqualTo("https://localhost:8443");
        assertThat(apiUrl("X-Forwarded-Proto", "http", "X-Forwarded-Port", "8081")).isEqualTo("http://localhost:8081");
    }

    @Test
    void listensOnHttpOnlyAndOnAllInterfacesByDefault() {
        var connectors = ((TomcatWebServer) context.getWebServer()).getTomcat().getService().findConnectors();
        assertThat(connectors).hasSize(1);
        assertThat(connectors[0].getSecure()).isFalse();
        assertThat(connectors[0].getProperty("address")).isNull();
    }

    @Test
    void neverSendsHstsSoHttpStaysUsable() throws Exception {
        assertThat(get("/actuator/health").headers().firstValue(HSTS)).isEmpty();
        var secure = get("/actuator/health", "X-Forwarded-Proto", "https", "X-Forwarded-Port", "443");
        assertThat(secure.headers().firstValue(HSTS)).isEmpty();
        assertThat(secure.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
    }

    @Test
    void acceptsListedAndSameOriginsOnBothProtocols() throws Exception {
        for (String origin : new String[] {"http://koonj.test", "https://koonj.test"}) {
            var response = get("/api/v1/projects", "Origin", origin);
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).hasValue(origin);
        }
        assertThat(get("/api/v1/projects", "Origin", "https://other.test").statusCode()).isEqualTo(403);

        // The console's own origin needs no CORS entry once the server knows the public protocol and port.
        assertThat(get("/api/v1/projects", "Origin", "https://localhost:8443").statusCode()).isEqualTo(403);
        assertThat(get("/api/v1/projects", "Origin", "https://localhost:8443",
                "X-Forwarded-Proto", "https", "X-Forwarded-Port", "8443").statusCode()).isEqualTo(401);
    }

    private String apiUrl(String... headers) throws Exception {
        return json.readTree(get("/v3/api-docs", headers).body()).path("servers").path(0).path("url").asText();
    }

    private HttpResponse<String> get(String path, String... headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (headers.length > 0) request.headers(headers);
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
