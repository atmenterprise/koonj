package uk.appsthatmatter.koonj.server.connectorruntime;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import uk.appsthatmatter.storage.connector.bundle.BundleException;
import uk.appsthatmatter.storage.connector.bundle.BundleVerifier;
import uk.appsthatmatter.storage.connector.bundle.catalog.Catalog;
import uk.appsthatmatter.storage.connector.bundle.signing.Hashes;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Reads the signed connector catalog at {@code KOONJ_CONNECTOR_CATALOG_URL} and downloads bundles from it. The
 * catalog must be signed by a trusted key (unless unsigned bundles are allowed), and every download must match the
 * SHA-256 the catalog lists before it is verified again as a bundle.
 */
@Component
public class ConnectorCatalogClient {
    private static final long MAX_CATALOG_BYTES = 4L * 1024 * 1024;
    private static final Duration CACHE = Duration.ofMinutes(5);
    private static final int MAX_REDIRECTS = 5;
    private final ConnectorRuntimeSettings settings;
    private final HttpClient http;
    private volatile Cached cached;

    @Autowired
    public ConnectorCatalogClient(ConnectorRuntimeSettings settings) {
        this(settings, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)));
    }

    /** For tests: {@code http} may carry its own TLS trust. Redirects are always followed here, never by the client. */
    ConnectorCatalogClient(ConnectorRuntimeSettings settings, HttpClient.Builder http) {
        this.settings = settings;
        this.http = http.followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** The catalog, or empty when the instance is offline. */
    public Optional<Catalog> catalog() throws IOException {
        if (settings.catalogUrl() == null) return Optional.empty();
        Cached current = cached;
        if (current != null && Instant.now().isBefore(current.expiresAt())) return Optional.of(current.catalog());
        URI index = URI.create(settings.catalogUrl());
        byte[] body = get(index, MAX_CATALOG_BYTES, true);
        byte[] signature = get(index.resolve(Catalog.SIGNATURE), 64 * 1024, false);
        Catalog catalog = Catalog.parse(body, signature, settings.trustedKeys(), settings.allowUnsigned());
        cached = new Cached(catalog, Instant.now().plus(CACHE));
        return Optional.of(catalog);
    }

    /**
     * Where a browser can download {@code entry}: its absolute HTTPS URL resolved against the catalog URL, or
     * {@code null} when that is not an HTTPS URL without user info.
     */
    public String downloadUrl(Catalog.Entry entry) {
        try {
            URI url = URI.create(settings.catalogUrl()).resolve(entry.url());
            return "https".equalsIgnoreCase(url.getScheme()) && url.getUserInfo() == null && url.getHost() != null
                    ? url.toString() : null;
        } catch (IllegalArgumentException | NullPointerException invalid) {
            return null;
        }
    }

    /** Downloads a catalog bundle and checks it against the catalog's SHA-256. */
    public byte[] download(Catalog.Entry entry) throws IOException {
        String location = downloadUrl(entry);
        if (location == null) throw new BundleException("Catalog bundles must be downloaded over HTTPS");
        URI url = URI.create(location);
        byte[] bytes = get(url, BundleVerifier.MAX_BUNDLE_BYTES, true);
        if (!Hashes.sha256(bytes).equals(entry.sha256())) {
            throw new BundleException("The downloaded bundle does not match the catalog's SHA-256");
        }
        return bytes;
    }

    /**
     * Fetches {@code url}, following up to {@value #MAX_REDIRECTS} redirects itself, because hosts such as GitHub
     * releases redirect downloads to a storage host. Every hop must be HTTPS without user info and inside the host
     * allowlist; the catalog's SHA-256 still pins what a bundle download may contain.
     */
    private byte[] get(URI url, long limit, boolean required) throws IOException {
        HttpResponse<InputStream> response = null;
        for (int hop = 0; ; hop++) {
            if (!"https".equalsIgnoreCase(url.getScheme()) || url.getUserInfo() != null || url.getHost() == null) {
                throw new BundleException("Connector downloads must use HTTPS");
            }
            if (!settings.allowsHost(url.getHost())) {
                throw new BundleException("The host " + url.getHost() + " is not in the allowlist");
            }
            var request = HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(2)).GET().build();
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while reading the connector catalog");
            }
            int status = response.statusCode();
            if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) break;
            response.body().close();
            String location = response.headers().firstValue("Location")
                    .orElseThrow(() -> new BundleException("The connector catalog redirected without a location"));
            if (hop + 1 >= MAX_REDIRECTS) throw new BundleException("The connector catalog redirected too many times");
            try {
                url = url.resolve(location);
            } catch (IllegalArgumentException invalid) {
                throw new BundleException("The connector catalog redirected to an invalid location");
            }
        }
        try (InputStream in = response.body()) {
            if (response.statusCode() == 404 && !required) return null;
            if (response.statusCode() != 200) {
                throw new BundleException("The connector catalog returned HTTP " + response.statusCode());
            }
            byte[] bytes = in.readNBytes((int) Math.min(limit + 1, Integer.MAX_VALUE - 8));
            if (bytes.length > limit) throw new BundleException("The connector catalog response is too large");
            return bytes;
        }
    }

    private record Cached(Catalog catalog, Instant expiresAt) {}
}
