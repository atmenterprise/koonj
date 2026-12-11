package uk.appsthatmatter.koonj.server.storageauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import uk.appsthatmatter.koonj.server.connectorruntime.ConnectorRuntimeSettings;
import uk.appsthatmatter.koonj.server.dto.StorageCredentialInput;
import uk.appsthatmatter.koonj.server.entity.ProviderType;
import uk.appsthatmatter.koonj.server.entity.StorageAuthMode;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.koonj.server.security.ProjectScope;
import uk.appsthatmatter.storage.connector.api.ConnectorApi;
import uk.appsthatmatter.storage.connector.api.config.ConfigField;
import uk.appsthatmatter.storage.connector.api.config.ConfigSchema;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorCapabilities;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;
import uk.appsthatmatter.storage.connector.api.descriptor.CredentialKind;
import uk.appsthatmatter.storage.connector.api.descriptor.Preset;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;
import uk.appsthatmatter.storage.connector.api.descriptor.StubStrategy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StorageAuthTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final String ENDPOINT = "https://archive.example.test";
    private static CredentialTarget target(String endpoint, Map<String, Object> options) {
        var connection = new StorageConnection();
        connection.setProjectId(PROJECT);
        connection.setId(UUID.fromString("00000000-0000-0000-0000-0000000000aa"));
        connection.setConnectorId("s3");
        connection.setPreset("minio");
        connection.setProviderType(ProviderType.MINIO);
        connection.setBasePathOrBucket("archive");
        connection.setEndpointUrl(endpoint);
        connection.setOptions(new java.util.LinkedHashMap<>(options));
        connection.setCredentialKind("access-keys");
        return CredentialTarget.from(connection);
    }

    @Test
    void envelopesBindToProjectConnectionConnectorAndTargetAndSurviveKeyRotation() throws Exception {
        var kms = new AwsKmsWrappingKeys("", "");
        String first = "first:" + fixtureKey((byte) 1);
        String second = "next:" + fixtureKey((byte) 2);
        var old = new StorageCredentialEncryption(JSON, kms, "local", "first", first);
        var current = new StorageCredentialEncryption(JSON, kms, "local", "next", first + "," + second);
        var options = Map.<String, Object>of("region", "us-east-1", "prefix", "archive-path", "pathStyle", true);
        var target = target(ENDPOINT, options);
        var input = new StorageCredentialInput("fixture-access-key", "fixture-credential-secret");
        byte[] firstEnvelope = old.encrypt(target, input.resolvedFields());
        assertThat(new String(firstEnvelope, StandardCharsets.UTF_8)).doesNotContain(input.accessKeyId(), input.secretAccessKey());
        assertThat(current.decrypt(target, firstEnvelope).fields()).containsEntry("accessKeyId", input.accessKeyId());
        assertThat(current.decrypt(target, firstEnvelope).kind()).isEqualTo("access-keys");
        assertThat(current.encrypt(target, input.resolvedFields())).isNotEqualTo(current.encrypt(target, input.resolvedFields()));
        assertThat(JSON.writeValueAsString(input)).doesNotContain(input.accessKeyId(), input.secretAccessKey());
        for (var wrongTarget : List.of(
                new CredentialTarget(UUID.randomUUID(), target.connection(), target.connectorId(), target.preset(),
                        target.location(), target.endpoint(), target.optionsDigest(), target.credentialKind(),
                        target.legacyProvider(), target.region(), target.prefix(), target.pathStyle()),
                new CredentialTarget(target.project(), UUID.randomUUID(), target.connectorId(), target.preset(),
                        target.location(), target.endpoint(), target.optionsDigest(), target.credentialKind(),
                        target.legacyProvider(), target.region(), target.prefix(), target.pathStyle()),
                new CredentialTarget(target.project(), target.connection(), "gcs", target.preset(),
                        target.location(), target.endpoint(), target.optionsDigest(), target.credentialKind(),
                        target.legacyProvider(), target.region(), target.prefix(), target.pathStyle()),
                new CredentialTarget(target.project(), target.connection(), target.connectorId(), target.preset(),
                        target.location(), target.endpoint(), target.optionsDigest(), "service-account",
                        target.legacyProvider(), target.region(), target.prefix(), target.pathStyle()),
                target("https://another.invalid", options),
                target(ENDPOINT, Map.of("region", "us-east-1", "prefix", "other-path", "pathStyle", true)))) {
            assertThatThrownBy(() -> current.decrypt(wrongTarget, firstEnvelope))
                    .isInstanceOf(StorageCredentialException.class).hasNoCause();
        }
        var tampered = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(firstEnvelope);
        tampered.put("revision", UUID.randomUUID().toString());
        byte[] modified = JSON.writeValueAsBytes(tampered);
        assertThatThrownBy(() -> current.decrypt(target, modified)).isInstanceOf(StorageCredentialException.class);
        var retired = new StorageCredentialEncryption(JSON, kms, "local", "next", second);
        assertThatThrownBy(() -> retired.decrypt(target, firstEnvelope)).hasMessageContaining("unavailable");
        assertThat(retired.decrypt(target, current.encrypt(target, input.resolvedFields())).fields())
                .containsEntry("accessKeyId", input.accessKeyId());
    }

    @Test
    void versionOneEnvelopesStillDecryptAfterTheConnectorMigration() {
        var encryption = new StorageCredentialEncryption(JSON, new AwsKmsWrappingKeys("", ""), "local", "test",
                "test:" + fixtureKey((byte) 7));
        var connection = new StorageConnection();
        connection.setProjectId(PROJECT);
        connection.setId(UUID.randomUUID());
        connection.setProviderType(ProviderType.MINIO);
        connection.setBasePathOrBucket("archive");
        connection.setEndpointUrl(ENDPOINT);
        connection.setRegion("eu-west-2");
        connection.setObjectPrefix("data");
        connection.setPathStyleAccessEnabled(true);
        connection.setAuthMode(StorageAuthMode.ENCRYPTED_CREDENTIALS);
        // An envelope written before connectors, bound to the provider type and S3 fields.
        uk.appsthatmatter.koonj.server.connectorruntime.ConnectorMigrationAccess.migrate(connection);
        byte[] legacy = encryption.encrypt(CredentialTarget.from(connection),
                Map.of("accessKeyId", "legacy-access", "secretAccessKey", "legacy-secret"), 1);

        var snapshot = encryption.decrypt(CredentialTarget.from(connection), legacy);
        assertThat(snapshot.kind()).isEqualTo("access-keys");
        assertThat(snapshot.fields()).containsEntry("accessKeyId", "legacy-access");
        assertThat(connection.getConnectorId()).isEqualTo("s3");
        assertThat(connection.getCredentialKind()).isEqualTo("access-keys");
        connection.getOptions().put("prefix", "moved");
        assertThatThrownBy(() -> encryption.decrypt(CredentialTarget.from(connection), legacy))
                .isInstanceOf(StorageCredentialException.class);
    }

    private static String fixtureKey(byte value) {
        byte[] key = new byte[32];
        Arrays.fill(key, value);
        return Base64.getEncoder().encodeToString(key);
    }

    @Test
    void credentialRefreshIsProjectBoundAndFailsClosedAtTheRefreshDeadline() {
        var time = new MutableClock();
        var reads = new AtomicInteger();
        SecretProvider backend = new SecretProvider() {
            @Override
            public VersionedSecret read(String path) {
                assertThat(path).isEqualTo("koonj/" + PROJECT + "/archive");
                int version = reads.incrementAndGet();
                if (version == 3) throw new StorageCredentialException("Store unavailable");
                var fields = JSON.createObjectNode().put("bucket", "archive").put("endpointUrl", ENDPOINT)
                        .put("objectPrefix", "safe/path").put("accessKeyId", "fixture-" + version)
                        .put("secretAccessKey", "fixture-secret").put("sessionToken", "fixture-token")
                        .put("expiresAt", time.instant().plusSeconds(8).toString());
                return new VersionedSecret(Integer.toString(version), fields);
            }
        };
        var reference = SecretReference.parse("aws-sm:archive");
        var provider = new RefreshingSecretCredentials("aws-sm",
                () -> backend.read(reference.path(PROJECT)).forTarget("archive", ENDPOINT, "safe/path"),
                PROJECT, UUID.randomUUID(), Duration.ofSeconds(30), time);

        assertThat(provider.current()).containsEntry("sessionToken", "fixture-token");
        assertThat(provider.current().get("accessKeyId")).isEqualTo("fixture-1");
        time.advance(7);
        assertThat(provider.current().get("accessKeyId")).isEqualTo("fixture-2");
        time.advance(7);
        // Connectors see an unchecked, sanitized failure they can report without the store's details.
        assertThatThrownBy(provider::current).isInstanceOf(CredentialUnavailableException.class).hasMessage("Store unavailable");
        assertThatThrownBy(provider::current).hasMessage("Store unavailable");
        assertThat(reads.get()).isEqualTo(3);
        time.advance(2);
        assertThat(provider.current().get("accessKeyId")).isEqualTo("fixture-4");
        assertThatThrownBy(() -> backend.read("koonj/" + PROJECT + "/archive")
                .forTarget("archive", "https://wrong.example.test", "safe/path")).hasMessageContaining("not bound");
        assertThatThrownBy(() -> SecretReference.parse("../different-project/archive"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void storedCredentialsReachConnectorsAsSecretsAndPickUpRotation() throws Exception {
        var connection = new StorageConnection();
        connection.setId(UUID.randomUUID());
        connection.setProjectId(PROJECT);
        connection.setConnectorId("s3");
        connection.setPreset("custom");
        connection.setProviderType(ProviderType.CUSTOM_S3);
        connection.setOptions(new java.util.LinkedHashMap<>(Map.of("prefix", "project-root")));
        connection.setAuthMode(StorageAuthMode.ENCRYPTED_CREDENTIALS);
        connection.setCredentialKind("access-keys");
        connection.setBasePathOrBucket("archive");
        connection.setEndpointUrl("https://objects.example.test");

        var jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("""
                create table storage_connections(id uuid primary key, project_id uuid, auth_mode varchar(40),
                credential_envelope varbinary(16384))
                """);
        var encryption = new StorageCredentialEncryption(JSON, new AwsKmsWrappingKeys("", ""),
                "local", "test", "test:" + fixtureKey((byte) 11));
        var target = CredentialTarget.from(connection);
        jdbc.update("insert into storage_connections values (?, ?, 'ENCRYPTED_CREDENTIALS', ?)", connection.getId(),
                connection.getProjectId(), encryption.encrypt(target, Map.of("accessKeyId", "fixture-1", "secretAccessKey", "a")));
        var factory = new StorageCredentialFactory(path -> { throw new AssertionError("Unexpected external credential read"); },
                new DatabaseStorageCredentials(jdbc, encryption), JSON, authentication(false, true, false, false),
                Duration.ofSeconds(1));

        try (var credentials = factory.create(connection)) {
            var secrets = (CredentialMaterial.Secrets) credentials.material();
            assertThat(secrets.kind()).isEqualTo("access-keys");
            assertThat(secrets.source().current()).containsEntry("accessKeyId", "fixture-1");
            jdbc.update("update storage_connections set credential_envelope = ? where id = ?",
                    encryption.encrypt(target, Map.of("accessKeyId", "fixture-2", "secretAccessKey", "b")), connection.getId());
            Thread.sleep(1100);
            assertThat(secrets.source().current()).containsEntry("accessKeyId", "fixture-2");
            assertThat(secrets.toString()).doesNotContain("fixture-2");
        }
    }

    @Test
    void connectorIdentitiesAreRefusedUnlessTheHostAllowsThem() {
        var gcs = descriptor("gcs", List.of("gcp-adc", "anonymous"));
        var denied = authentication(false, false, false, false);
        var connection = draft("gcs");
        assertThatThrownBy(() -> denied.configure(connection, settings("gcs", StorageAuthMode.CONNECTOR_IDENTITY,
                "gcp-adc"), gcs)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("gcp-adc");
        denied.configure(connection, settings("gcs", StorageAuthMode.CONNECTOR_IDENTITY, "anonymous"), gcs);
        assertThat(connection.getIdentityMode()).isEqualTo("anonymous");

        var allowed = authentication(false, false, false, true);
        allowed.configure(connection, settings("gcs", StorageAuthMode.CONNECTOR_IDENTITY, "gcp-adc"), gcs);
        assertThat(connection.getAuthMode()).isEqualTo(StorageAuthMode.CONNECTOR_IDENTITY);
        assertThat(connection.getIdentityMode()).isEqualTo("gcp-adc");
        assertThatThrownBy(() -> allowed.configure(connection, settings("gcs", StorageAuthMode.CONNECTOR_IDENTITY,
                "azure-default-credential"), gcs)).isInstanceOf(IllegalArgumentException.class);
        assertThat(allowed.allowsIdentity("azure-default-credential")).isFalse();
        assertThat(authentication(false, false, true, false).allowsIdentity("azure-default-credential")).isTrue();

        // AWS-only modes stay with the S3 connector.
        assertThatThrownBy(() -> allowed.configure(connection, settings("gcs", StorageAuthMode.SECRET_REF, null), gcs))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> allowed.configure(connection, settings("gcs", StorageAuthMode.AWS_ASSUME_ROLE, null), gcs))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static StorageAuthentication authentication(boolean defaultChain, boolean insecure, boolean azure, boolean gcp) {
        return new StorageAuthentication("", defaultChain, insecure, new ConnectorRuntimeSettings("", "", false,
                true, System.getProperty("java.io.tmpdir"), "", azure, gcp));
    }

    private static StorageConnection draft(String connectorId) {
        var connection = new StorageConnection();
        connection.setProjectId(PROJECT);
        connection.setConnectorId(connectorId);
        connection.setBasePathOrBucket("archive");
        return connection;
    }

    private static StorageAuthentication.Settings settings(String connectorId, StorageAuthMode mode, String identity) {
        return new StorageAuthentication.Settings(connectorId, "default", null, null, mode, identity, null, null, false);
    }

    private static ConnectorDescriptor descriptor(String id, List<String> identities) {
        return new ConnectorDescriptor(id, "1.0.0", ConnectorApi.VERSION, id, "cloud",
                List.of(Preset.of("default", "Default", "cloud")),
                new ConnectorCapabilities(StorageKind.OBJECT, false, true, StubStrategy.NONE, true, false, false),
                ConfigSchema.EMPTY, List.of(new CredentialKind("service-account", "Service account",
                        ConfigSchema.of(ConfigField.string("json", "Key").asRequired().asSecret()))), identities);
    }

    @Test
    void awsRoleIdentityAndSessionPolicyAreScoped() throws IOException {
        var authentication = new StorageAuthentication("test-namespace", false, false, new ConnectorRuntimeSettings(
                "", "", false, true, System.getProperty("java.io.tmpdir"), "", false, false));
        String role = "arn:aws:iam::123456789012:role/archive";
        String externalId = authentication.externalId(PROJECT, role);
        assertThat(authentication.externalId(PROJECT, role + "-secondary")).isEqualTo(externalId);
        assertThat(authentication.externalId(UUID.randomUUID(), role)).isNotEqualTo(externalId);
        assertThat(authentication.externalId(PROJECT, role.replace("123456789012", "123456789013"))).isNotEqualTo(externalId);
        var factory = new StorageCredentialFactory(null, null, JSON, authentication, Duration.ofSeconds(30));
        var policy = JSON.readTree(factory.sessionPolicy("aws", "archive", "data/project"));
        assertThat(policy.at("/Statement/0/Condition/StringLike/s3:prefix").asText()).isEqualTo("data/project/*");
        assertThat(policy.at("/Statement/1/Resource").asText()).isEqualTo("arn:aws:s3:::archive/data/project/*");
        assertThatThrownBy(() -> factory.sessionPolicy("aws", "archive", "data/*")).hasMessageContaining("unsupported");
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(long seconds) { now = now.plusSeconds(seconds); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
