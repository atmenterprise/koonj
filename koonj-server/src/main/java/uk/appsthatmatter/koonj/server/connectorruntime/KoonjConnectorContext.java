package uk.appsthatmatter.koonj.server.connectorruntime;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import org.springframework.core.env.Environment;
import uk.appsthatmatter.storage.connector.api.ConnectorContext;
import uk.appsthatmatter.storage.connector.api.ConnectorMetrics;
import uk.appsthatmatter.storage.connector.api.ConnectorSettings;
import uk.appsthatmatter.storage.connector.api.StorageException;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * What Koonj gives an open connector: a logger, Micrometer metrics tagged with the connector, settings read from
 * {@code KOONJ_CONNECTOR_<ID>_<SETTING>} and the storage host allowlist. Connectors never read the environment.
 */
final class KoonjConnectorContext implements ConnectorContext {
    /** Settings that predate the connector runtime and keep working. */
    private static final Map<String, Map<String, String>> LEGACY_SETTINGS = Map.of(
            "s3", Map.of("max-connections", "koonj.storage.s3.max-connections",
                    "connection-acquire-timeout", "koonj.storage.s3.connection-acquire-timeout"));

    private final String connectorId;
    private final System.Logger logger;
    private final ConnectorMetrics metrics;
    private final ConnectorSettings settings;
    private final ConnectorRuntimeSettings runtime;

    KoonjConnectorContext(String connectorId, Environment environment, MeterRegistry meters, ConnectorRuntimeSettings runtime) {
        this.connectorId = connectorId;
        this.logger = System.getLogger("koonj.connector." + connectorId);
        this.runtime = runtime;
        this.settings = key -> setting(environment, connectorId, key);
        this.metrics = meters == null ? ConnectorMetrics.NOOP : new ConnectorMetrics() {
            @Override
            public void count(String name, long amount, Map<String, String> tags) {
                meters.counter(name, tags(tags)).increment(amount);
            }

            @Override
            public void time(String name, Duration duration, Map<String, String> tags) {
                meters.timer(name, tags(tags)).record(duration);
            }
        };
    }

    private List<Tag> tags(Map<String, String> tags) {
        var result = new ArrayList<Tag>();
        result.add(Tag.of("connector", connectorId));
        tags.forEach((key, value) -> result.add(Tag.of(key, value)));
        return result;
    }

    /** {@code azure-blob} and {@code block-size} read {@code KOONJ_CONNECTOR_AZURE_BLOB_BLOCK_SIZE}. */
    static String environmentName(String connectorId, String key) {
        return ("KOONJ_CONNECTOR_" + connectorId + "_" + key).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_");
    }

    static Optional<String> setting(Environment environment, String connectorId, String key) {
        String value = environment.getProperty(environmentName(connectorId, key));
        if (value == null) value = environment.getProperty("koonj.connectors.settings." + connectorId + "." + key);
        if (value == null) {
            String legacy = LEGACY_SETTINGS.getOrDefault(connectorId, Map.of()).get(key);
            if (legacy != null) value = environment.getProperty(legacy);
        }
        return Optional.ofNullable(value).filter(text -> !text.isBlank());
    }

    @Override public System.Logger logger() { return logger; }

    @Override public ConnectorMetrics metrics() { return metrics; }

    @Override public ConnectorSettings settings() { return settings; }

    @Override
    public void checkHost(String host) throws StorageException {
        if (!runtime.allowsHost(host)) {
            throw new StorageException(StorageException.Reason.INVALID_CONFIGURATION,
                    "The storage host is not in this deployment's allowlist");
        }
    }

    @Override public Path stagingDirectory() { return null; }
}
