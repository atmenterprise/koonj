package uk.appsthatmatter.koonj.server.storageauth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uk.appsthatmatter.koonj.server.connectorruntime.ConnectorRuntimeSettings;
import uk.appsthatmatter.koonj.server.connectorruntime.LegacyProviders;
import uk.appsthatmatter.koonj.server.entity.StorageAuthMode;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.storage.connector.api.descriptor.ConnectorDescriptor;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Koonj's rules for how a connection authenticates. The core keeps its own modes (host identity, encrypted
 * credentials, AWS Secrets Manager references and AWS role assumption with Koonj's external ID). Ambient identities
 * that a connector declares, such as {@code gcp-adc}, are allowed only when the deployment turns them on.
 */
@Component
public class StorageAuthentication {
    public static final String HOST = "host";
    public static final String AWS_DEFAULT_CHAIN = "aws-default-chain";
    public static final String AZURE_DEFAULT_CREDENTIAL = "azure-default-credential";
    public static final String GCP_ADC = "gcp-adc";
    /** Identity modes that use no ambient credentials of the host. */
    private static final java.util.Set<String> NO_AMBIENT_CREDENTIALS = java.util.Set.of("anonymous");
    private static final Pattern ROLE_ARN = Pattern.compile("arn:(aws(?:-[a-z0-9-]+)?):iam::([0-9]{12}):role/[A-Za-z0-9+=,.@_/!-]+");

    private final String externalIdNamespace;
    private final boolean allowDefaultChain;
    private final boolean allowInsecureEndpoints;
    private final ConnectorRuntimeSettings runtime;

    public StorageAuthentication(
            @Value("${KOONJ_AWS_EXTERNAL_ID_NAMESPACE:}") String externalIdNamespace,
            @Value("${KOONJ_AWS_ALLOW_DEFAULT_CHAIN:true}") boolean allowDefaultChain,
            @Value("${KOONJ_STORAGE_ALLOW_INSECURE_ENDPOINTS:false}") boolean allowInsecureEndpoints,
            ConnectorRuntimeSettings runtime) {
        this.externalIdNamespace = externalIdNamespace;
        this.allowDefaultChain = allowDefaultChain;
        this.allowInsecureEndpoints = allowInsecureEndpoints;
        this.runtime = runtime;
    }

    /** The authentication part of a connection request, after legacy fields are mapped. */
    /** Host identities that read the server's own cloud credentials, and the setting that enables each. */
    private static final java.util.Map<String, String> IDENTITY_SETTINGS = java.util.Map.of(
            AWS_DEFAULT_CHAIN, "KOONJ_AWS_ALLOW_DEFAULT_CHAIN",
            AZURE_DEFAULT_CREDENTIAL, "KOONJ_AZURE_ALLOW_DEFAULT_CREDENTIAL",
            GCP_ADC, "KOONJ_GCP_ALLOW_ADC");

    public record Settings(String connectorId, String preset, String endpoint, String prefix, StorageAuthMode mode,
                           String identityMode, String secretRef, String roleArn, boolean credentialsSubmitted) {}

    public String externalId(UUID project, String roleArn) {
        var match = ROLE_ARN.matcher(roleArn == null ? "" : roleArn);
        if (roleArn == null || roleArn.length() > 255 || !match.matches()) {
            throw new IllegalArgumentException("Enter a valid IAM role ARN");
        }
        if (externalIdNamespace.isBlank()) {
            throw new IllegalArgumentException("The deployment must configure an AWS external ID namespace to use IAM roles");
        }
        String binding = externalIdNamespace + ":" + project + ":" + match.group(1) + ":" + match.group(2);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(binding.getBytes(StandardCharsets.UTF_8));
            return "koonj-" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable");
        }
    }

    public void configure(StorageConnection connection, Settings request, ConnectorDescriptor descriptor) {
        boolean s3 = LegacyProviders.S3.equals(request.connectorId());
        boolean aws = s3 && "aws".equals(request.preset());
        boolean hostIdentity = descriptor.identityModes().contains(HOST);
        boolean secrets = !descriptor.credentialKinds().isEmpty();
        StorageAuthMode mode = request.mode();
        if (mode == null && request.connectorId().equals(connection.getConnectorId())
                && java.util.Objects.equals(request.preset(), connection.getPreset())) {
            mode = connection.getAuthMode();
        }
        if (mode == null) {
            if (hostIdentity && !secrets) mode = StorageAuthMode.HOST_IDENTITY;
            else if (request.identityMode() != null) mode = StorageAuthMode.CONNECTOR_IDENTITY;
            else if (aws && request.secretRef() == null && !request.credentialsSubmitted()) {
                mode = allowDefaultChain ? StorageAuthMode.AWS_DEFAULT_CHAIN : StorageAuthMode.AWS_ASSUME_ROLE;
            } else mode = request.secretRef() != null ? StorageAuthMode.SECRET_REF : StorageAuthMode.ENCRYPTED_CREDENTIALS;
        }
        String reference = request.secretRef();
        String role = request.roleArn();
        String identity = mode == StorageAuthMode.CONNECTOR_IDENTITY ? request.identityMode() : null;
        if (request.endpoint() != null) validateEndpoint(request.endpoint());
        if (aws && request.endpoint() != null) {
            throw new IllegalArgumentException("An endpoint override requires a custom S3 provider");
        }
        if ((mode == StorageAuthMode.SECRET_REF) != (reference != null)
                || (mode == StorageAuthMode.AWS_ASSUME_ROLE) != (role != null)
                || (mode == StorageAuthMode.CONNECTOR_IDENTITY) != (request.identityMode() != null)
                || (request.credentialsSubmitted() && mode != StorageAuthMode.ENCRYPTED_CREDENTIALS)) {
            throw new IllegalArgumentException("Supply only the authentication settings required by the selected mode");
        }
        boolean supported = switch (mode) {
            case HOST_IDENTITY -> hostIdentity;
            case AWS_DEFAULT_CHAIN -> aws && allowDefaultChain;
            case AWS_ASSUME_ROLE -> aws;
            // AWS Secrets Manager references hold S3 access keys bound to the bucket, endpoint and prefix.
            case SECRET_REF -> s3;
            case ENCRYPTED_CREDENTIALS -> secrets;
            case CONNECTOR_IDENTITY -> descriptor.identityModes().contains(identity) && !HOST.equals(identity)
                    && allowsIdentity(identity);
            case MIGRATION_REQUIRED -> false;
        };
        if (!supported && mode == StorageAuthMode.CONNECTOR_IDENTITY && descriptor.identityModes().contains(identity)
                && IDENTITY_SETTINGS.containsKey(identity)) {
            throw new IllegalArgumentException("Identity mode " + identity + " is disabled on this server. An administrator can enable it with "
                    + IDENTITY_SETTINGS.get(identity));
        }
        if (!supported) throw new IllegalArgumentException("Select a supported storage authentication mode");

        if (reference != null) SecretReference.parse(reference);
        if (mode == StorageAuthMode.AWS_ASSUME_ROLE && request.prefix() != null
                && !request.prefix().matches("[A-Za-z0-9_./-]+")) {
            throw new IllegalArgumentException("The IAM role storage prefix contains unsupported characters");
        }
        String externalId = role == null ? null : externalId(connection.getProjectId(), role);
        connection.setAuthMode(mode);
        connection.setIdentityMode(identity);
        connection.setSecretRef(reference);
        connection.setAwsRoleArn(role);
        connection.setAwsExternalId(externalId);
    }

    public boolean allowsDefaultChain() {
        return allowDefaultChain;
    }

    /**
     * Whether connections may use a connector's ambient identity. Identities that would lend the host's own cloud
     * credentials to a project are off unless the deployment turns them on; unknown ones are refused.
     */
    public boolean allowsIdentity(String mode) {
        if (mode == null) return false;
        return switch (mode) {
            case AWS_DEFAULT_CHAIN -> allowDefaultChain;
            case AZURE_DEFAULT_CREDENTIAL -> runtime.allowAzureDefaultCredential();
            case GCP_ADC -> runtime.allowGcpAdc();
            default -> NO_AMBIENT_CREDENTIALS.contains(mode);
        };
    }

    private void validateEndpoint(String endpoint) {
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Enter a valid storage endpoint URL");
        }
        if (uri.getHost() == null || !("https".equalsIgnoreCase(uri.getScheme())
                || allowInsecureEndpoints && "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Enter an HTTPS storage endpoint URL without credentials, query or fragment");
        }
        if (!runtime.allowsHost(uri.getHost())) {
            throw new IllegalArgumentException("The storage host is not in this deployment's allowlist");
        }
    }
}
