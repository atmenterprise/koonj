package uk.appsthatmatter.koonj.server.storageauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import software.amazon.awssdk.core.exception.SdkClientException;
import uk.appsthatmatter.koonj.server.connector.S3CompatibleStorageConnector;
import uk.appsthatmatter.koonj.server.dto.StorageCredentialInput;
import uk.appsthatmatter.koonj.server.entity.ProviderType;
import uk.appsthatmatter.koonj.server.entity.StorageAuthMode;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Regression for archives of files around 1 GB failing with "Could not communicate with the S3 endpoint".
 * A multipart upload queues every part at once, so parts beyond the connection pool wait for a connection.
 * Netty's 10 second acquire timeout expired on slower endpoints and the whole upload was aborted.
 * The test scales the scenario down: one pooled connection, slow part uploads and a 32 MiB file (4 parts).
 */
class S3MultipartUploadTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int PART_DELAY_MILLIS = 300;
    private static final byte[] BODY = new byte[32 * 1024 * 1024];

    private final AtomicInteger uploadedParts = new AtomicInteger();
    private final AtomicInteger completedUploads = new AtomicInteger();
    private final AtomicInteger abortedUploads = new AtomicInteger();
    private HttpServer server;
    private ExecutorService handlers;
    private StorageConnection connection;
    private S3CredentialFactory credentials;

    @BeforeEach
    void startFakeS3() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        handlers = Executors.newFixedThreadPool(8);
        server.setExecutor(handlers);
        server.createContext("/archive", this::handle);
        server.start();

        connection = new StorageConnection();
        connection.setId(UUID.randomUUID());
        connection.setProviderType(ProviderType.CUSTOM_S3);
        connection.setAuthMode(StorageAuthMode.ENCRYPTED_CREDENTIALS);
        connection.setBasePathOrBucket("archive");
        connection.setEndpointUrl("http://127.0.0.1:" + server.getAddress().getPort());
        connection.setObjectPrefix("project-root");

        var jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("""
                create table storage_connections(id uuid primary key, project_id uuid, auth_mode varchar(40),
                credential_envelope varbinary(16384))
                """);
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 7);
        var encryption = new StorageCredentialEncryption(JSON, new AwsKmsWrappingKeys("", ""),
                "local", "test", "test:" + Base64.getEncoder().encodeToString(key));
        byte[] envelope = encryption.encrypt(CredentialTarget.from(connection),
                new StorageCredentialInput("fixture-access", "fixture-secret"));
        jdbc.update("insert into storage_connections values (?, ?, 'ENCRYPTED_CREDENTIALS', ?)",
                connection.getId(), connection.getProjectId(), envelope);
        credentials = new S3CredentialFactory(path -> { throw new AssertionError("Unexpected external credential read"); },
                new DatabaseStorageCredentials(jdbc, encryption), JSON,
                new StorageAuthentication("", false, true), Duration.ofMinutes(5));
    }

    @AfterEach
    void stopFakeS3() {
        server.stop(0);
        handlers.shutdownNow();
    }

    @Test
    void queuedPartsWaitForAPooledConnectionInsteadOfAbortingTheUpload() throws IOException {
        try (var connector = new S3CompatibleStorageConnector(credentials, 1,
                S3CompatibleStorageConnector.DEFAULT_CONNECTION_ACQUIRE_TIMEOUT)) {
            connector.writeStream(connection, "large-file", new ByteArrayInputStream(BODY), BODY.length, "STANDARD");
        }
        assertThat(uploadedParts.get()).isEqualTo(4);
        assertThat(completedUploads.get()).isEqualTo(1);
        assertThat(abortedUploads.get()).isZero();
    }

    @Test
    void anAcquireTimeoutShorterThanThePartQueueStillFailsAndIsReportedAsCommunicationFailure() {
        // Reproduces the original failure mode: the last parts wait ~900 ms for the only connection.
        try (var connector = new S3CompatibleStorageConnector(credentials, 1, Duration.ofMillis(100))) {
            assertThatThrownBy(() -> connector.writeStream(connection, "large-file",
                    new ByteArrayInputStream(BODY), BODY.length, "STANDARD"))
                    .isInstanceOf(SdkClientException.class)
                    .hasMessage(StorageSdkErrors.COMMUNICATION_FAILURE);
        }
        assertThat(completedUploads.get()).isZero();
    }

    @Test
    void connectorRejectsUnusablePoolSettings() {
        assertThatThrownBy(() -> new S3CompatibleStorageConnector(credentials, 0, Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-connections");
        assertThatThrownBy(() -> new S3CompatibleStorageConnector(credentials, 4, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("connection-acquire-timeout");
    }

    @Test
    void maskedCommunicationFailuresKeepTheirRootCauseForLogs() {
        var failure = SdkClientException.create("Unable to execute HTTP request: Acquire operation took longer",
                new TimeoutException("Acquire operation took longer than 10000 milliseconds.\nsecond line"));
        assertThat(StorageSdkErrors.describe(failure))
                .contains("SdkClientException: Unable to execute HTTP request")
                .contains("TimeoutException: Acquire operation took longer than 10000 milliseconds.")
                .doesNotContain("second line");
    }

    private void handle(HttpExchange exchange) throws IOException {
        String query = exchange.getRequestURI().getRawQuery();
        String verb = exchange.getRequestMethod();
        exchange.getRequestBody().transferTo(OutputStream.nullOutputStream());
        exchange.getResponseHeaders().set("Content-Type", "application/xml");
        if (!"/archive/project-root/large-file".equals(exchange.getRequestURI().getPath()) || query == null) {
            respond(exchange, 400, "<Error><Code>InvalidRequest</Code></Error>");
        } else if ("POST".equals(verb) && query.contains("uploads")) {
            respond(exchange, 200, """
                    <InitiateMultipartUploadResult><Bucket>archive</Bucket><Key>project-root/large-file</Key>
                    <UploadId>test-upload</UploadId></InitiateMultipartUploadResult>
                    """);
        } else if ("PUT".equals(verb) && query.contains("partNumber")) {
            try {
                Thread.sleep(PART_DELAY_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            uploadedParts.incrementAndGet();
            exchange.getResponseHeaders().set("ETag", "\"part-etag\"");
            respond(exchange, 200, "");
        } else if ("POST".equals(verb) && query.contains("uploadId")) {
            completedUploads.incrementAndGet();
            respond(exchange, 200, """
                    <CompleteMultipartUploadResult><Bucket>archive</Bucket><Key>project-root/large-file</Key>
                    <ETag>"completed"</ETag></CompleteMultipartUploadResult>
                    """);
        } else if ("DELETE".equals(verb) && query.contains("uploadId")) {
            abortedUploads.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        } else {
            respond(exchange, 400, "<Error><Code>InvalidRequest</Code></Error>");
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
