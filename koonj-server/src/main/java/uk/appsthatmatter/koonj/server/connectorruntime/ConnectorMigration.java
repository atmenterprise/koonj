package uk.appsthatmatter.koonj.server.connectorruntime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import uk.appsthatmatter.koonj.server.entity.ProjectConnector;
import uk.appsthatmatter.koonj.server.entity.StorageAuthMode;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.koonj.server.repository.ProjectConnectorRepository;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;
import uk.appsthatmatter.storage.connector.bundle.BundleException;

import java.util.LinkedHashMap;

/**
 * Moves storage connections from compiled-in provider types to installed connectors, once, at startup.
 *
 * <ol>
 *   <li>Drops the enum constraints that Hibernate's schema update cannot change: {@code provider_type} becomes
 *       nullable and {@code auth_mode} accepts {@code CONNECTOR_IDENTITY}.</li>
 *   <li>Maps {@code LOCAL}/{@code NAS} to {@code local}, {@code SMB} to {@code smb}, and the S3 providers to
 *       {@code s3} with the matching preset; copies region, prefix and path style into options.</li>
 *   <li>Installs {@code smb} and {@code s3} from the bootstrap bundles shipped with this server, only if
 *       connections use them, and enables them only in the projects that do. Fresh installs get only
 *       {@code local}.</li>
 * </ol>
 *
 * It runs before message listeners start, so transfer workers never see an unmigrated connection.
 */
@Component
public class ConnectorMigration implements SmartInitializingSingleton {
    private static final Logger LOG = LoggerFactory.getLogger(ConnectorMigration.class);
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final StorageConnectionRepository connections;
    private final ProjectConnectorRepository projectSettings;
    private final ConnectorAdministration administration;
    private final ConnectorRegistry registry;

    public ConnectorMigration(JdbcTemplate jdbc, TransactionTemplate transaction, StorageConnectionRepository connections,
                              ProjectConnectorRepository projectSettings, ConnectorAdministration administration,
                              ConnectorRegistry registry) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.connections = connections;
        this.projectSettings = projectSettings;
        this.administration = administration;
        this.registry = registry;
    }

    @Override
    public void afterSingletonsInstantiated() {
        relaxLegacyConstraints();
        int migrated = transaction.execute(status -> {
            int count = 0;
            for (StorageConnection connection : connections.findAll()) {
                if (connection.getConnectorId() != null || connection.getProviderType() == null) continue;
                migrate(connection);
                connections.save(connection);
                count++;
            }
            return count;
        });
        if (migrated > 0) LOG.info("Migrated {} storage connections to connector ids", migrated);
        administration.refreshBootstrap();
        for (String connectorId : connections.connectorIdsInUse()) {
            if (registry.isBuiltIn(connectorId)) continue;
            try {
                administration.installBootstrap(connectorId).ifPresent(installed -> LOG.info(
                        "Installed bootstrap connector id={} version={} for existing connections",
                        installed.getConnectorId(), installed.getVersion()));
            } catch (BundleException failure) {
                LOG.error("Could not install bootstrap connector {}: {}", connectorId, failure.getMessage());
                continue;
            }
            transaction.executeWithoutResult(status -> {
                for (var project : connections.projectsUsing(connectorId)) {
                    if (projectSettings.findByProjectIdAndConnectorId(project, connectorId).isPresent()) continue;
                    var setting = new ProjectConnector();
                    setting.setProjectId(project);
                    setting.setConnectorId(connectorId);
                    setting.setEnabled(true);
                    projectSettings.save(setting);
                }
            });
        }
    }

    static void migrate(StorageConnection connection) {
        var mapping = LegacyProviders.of(connection.getProviderType());
        connection.setConnectorId(mapping.connectorId());
        connection.setPreset(mapping.preset());
        var options = new LinkedHashMap<String, Object>();
        if (connection.getOptions() != null) options.putAll(connection.getOptions());
        if (LegacyProviders.S3.equals(mapping.connectorId())) {
            if (connection.getRegion() != null) options.putIfAbsent("region", connection.getRegion());
            if (connection.getObjectPrefix() != null) options.putIfAbsent("prefix", connection.getObjectPrefix());
            options.putIfAbsent("pathStyle", connection.isPathStyleAccessEnabled());
        }
        connection.setOptions(options);
        if (connection.getAuthMode() == StorageAuthMode.ENCRYPTED_CREDENTIALS && connection.getCredentialKind() == null) {
            // Version 1 envelopes hold S3 access keys.
            connection.setCredentialKind("access-keys");
        }
    }

    private void relaxLegacyConstraints() {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) return null;
            try (var statement = connection.createStatement()) {
                statement.execute("ALTER TABLE storage_connections ALTER COLUMN provider_type DROP NOT NULL");
                // Hibernate's schema update does not expand an existing enum CHECK.
                statement.execute("""
                        DO $$
                        DECLARE legacy record;
                        BEGIN
                            FOR legacy IN
                                SELECT conname FROM pg_constraint
                                WHERE conrelid = 'storage_connections'::regclass AND contype = 'c'
                                    AND pg_get_constraintdef(oid) LIKE '%auth_mode%MIGRATION_REQUIRED%'
                                    AND pg_get_constraintdef(oid) NOT LIKE '%CONNECTOR_IDENTITY%'
                            LOOP
                                EXECUTE format('ALTER TABLE storage_connections DROP CONSTRAINT %I', legacy.conname);
                                EXECUTE format('ALTER TABLE storage_connections ADD CONSTRAINT %I CHECK
                                    (auth_mode IN (''HOST_IDENTITY'', ''AWS_DEFAULT_CHAIN'', ''AWS_ASSUME_ROLE'',
                                    ''SECRET_REF'', ''ENCRYPTED_CREDENTIALS'', ''MIGRATION_REQUIRED'',
                                    ''CONNECTOR_IDENTITY''))', legacy.conname);
                            END LOOP;
                        END $$;
                        """);
            }
            return null;
        });
    }
}
