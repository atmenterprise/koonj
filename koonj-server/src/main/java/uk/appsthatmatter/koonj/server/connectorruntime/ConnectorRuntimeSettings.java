package uk.appsthatmatter.koonj.server.connectorruntime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uk.appsthatmatter.storage.connector.bundle.BundleException;
import uk.appsthatmatter.storage.connector.bundle.signing.TrustedKeys;

import java.net.URI;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Instance-wide connector runtime settings ({@code KOONJ_CONNECTOR_*} and the storage host allowlist). */
@Component
public class ConnectorRuntimeSettings {
    private final String catalogUrl;
    private final TrustedKeys trustedKeys;
    private final boolean allowUnsigned;
    private final boolean allowUpload;
    private final Path cacheDirectory;
    private final List<String> hostAllowlist;
    private final boolean allowAzureDefaultCredential;
    private final boolean allowGcpAdc;

    public ConnectorRuntimeSettings(
            @Value("${koonj.connectors.catalog-url:}") String catalogUrl,
            @Value("${koonj.connectors.trusted-keys:}") String trustedKeys,
            @Value("${koonj.connectors.allow-unsigned:false}") boolean allowUnsigned,
            @Value("${koonj.connectors.allow-upload:true}") boolean allowUpload,
            @Value("${koonj.connectors.cache-dir:${java.io.tmpdir}/koonj-connectors}") String cacheDirectory,
            @Value("${koonj.connectors.host-allowlist:}") String hostAllowlist,
            @Value("${koonj.connectors.azure-allow-default-credential:false}") boolean allowAzureDefaultCredential,
            @Value("${koonj.connectors.gcp-allow-adc:false}") boolean allowGcpAdc) {
        this.catalogUrl = catalogUrl.isBlank() ? null : catalogUrl.strip();
        if (this.catalogUrl != null) {
            URI uri = URI.create(this.catalogUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
                throw new IllegalArgumentException("KOONJ_CONNECTOR_CATALOG_URL must be an HTTPS URL without credentials");
            }
        }
        try {
            this.trustedKeys = trustedKeys.isBlank() ? TrustedKeys.NONE : TrustedKeys.parse(trustedKeys);
        } catch (BundleException invalid) {
            throw new IllegalArgumentException("KOONJ_CONNECTOR_TRUSTED_KEYS must hold Ed25519 public keys", invalid);
        }
        this.allowUnsigned = allowUnsigned;
        this.allowUpload = allowUpload;
        this.cacheDirectory = Path.of(cacheDirectory).toAbsolutePath().normalize();
        this.hostAllowlist = Arrays.stream(hostAllowlist.split(","))
                .map(host -> host.strip().toLowerCase(Locale.ROOT)).filter(host -> !host.isEmpty()).toList();
        for (String pattern : this.hostAllowlist) {
            if (!pattern.matches("(\\*\\.)?[a-z0-9]([a-z0-9.:\\[\\]-]*[a-z0-9\\]])?")) {
                throw new IllegalArgumentException("KOONJ_STORAGE_HOST_ALLOWLIST entries are host names, *.domain or IP addresses");
            }
        }
        this.allowAzureDefaultCredential = allowAzureDefaultCredential;
        this.allowGcpAdc = allowGcpAdc;
    }

    /** The catalog index URL, or {@code null} when the instance is offline (upload only). */
    public String catalogUrl() { return catalogUrl; }

    public TrustedKeys trustedKeys() { return trustedKeys; }

    public boolean allowUnsigned() { return allowUnsigned; }

    public boolean allowUpload() { return allowUpload; }

    public Path cacheDirectory() { return cacheDirectory; }

    public boolean allowAzureDefaultCredential() { return allowAzureDefaultCredential; }

    public boolean allowGcpAdc() { return allowGcpAdc; }

    /** Whether connectors may reach {@code host}. An empty allowlist allows every host. */
    public boolean allowsHost(String host) {
        if (hostAllowlist.isEmpty()) return true;
        if (host == null) return false;
        String name = host.toLowerCase(Locale.ROOT);
        if (name.endsWith(".")) name = name.substring(0, name.length() - 1);
        for (String pattern : hostAllowlist) {
            if (pattern.startsWith("*.") ? name.endsWith(pattern.substring(1)) : name.equals(pattern)) return true;
        }
        return false;
    }
}
