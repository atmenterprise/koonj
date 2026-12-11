package uk.appsthatmatter.koonj.server.connectorruntime;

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
    private final ConnectorRuntimeSettings settings;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private volatile Cached cached;

    public ConnectorCatalogClient(ConnectorRuntimeSettings settings) {
        this.settings = settings;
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

    /** Downloads a catalog bundle and checks it against the catalog's SHA-256. */
    public byte[] download(Catalog.Entry entry) throws IOException {
        URI url = URI.create(settings.catalogUrl()).resolve(entry.url());
        if (!"https".equalsIgnoreCase(url.getScheme()) || url.getUserInfo() != null) {
            throw new BundleException("Catalog bundles must be downloaded over HTTPS");
        }
        byte[] bytes = get(url, BundleVerifier.MAX_BUNDLE_BYTES, true);
        if (!Hashes.sha256(bytes).equals(entry.sha256())) {
            throw new BundleException("The downloaded bundle does not match the catalog's SHA-256");
        }
        return bytes;
    }

    private byte[] get(URI url, long limit, boolean required) throws IOException {
        if (!settings.allowsHost(url.getHost())) throw new BundleException("The catalog host is not in the allowlist");
        var request = HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(2)).GET().build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while reading the connector catalog");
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
