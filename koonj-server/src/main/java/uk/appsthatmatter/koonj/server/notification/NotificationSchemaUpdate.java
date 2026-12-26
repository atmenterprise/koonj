package uk.appsthatmatter.koonj.server.notification;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Lets databases created before newer event types store them. */
@Component
class NotificationSchemaUpdate implements ApplicationRunner {
    private final JdbcTemplate jdbc;

    NotificationSchemaUpdate(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void run(ApplicationArguments args) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) return null;
            try (var statement = connection.createStatement()) {
                // Hibernate's schema update does not expand an existing enum CHECK. The entity already limits the values.
                statement.execute("""
                        DO $$
                        DECLARE legacy record;
                        BEGIN
                            FOR legacy IN
                                SELECT conrelid::regclass AS name, conname FROM pg_constraint
                                WHERE conrelid IN ('notification_rules'::regclass, 'notification_delivery_logs'::regclass)
                                    AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%event_type%'
                                    AND pg_get_constraintdef(oid) NOT LIKE '%POLICY_RUN%'
                            LOOP
                                EXECUTE format('ALTER TABLE %s DROP CONSTRAINT IF EXISTS %I', legacy.name, legacy.conname);
                            END LOOP;
                        END $$;
                        """);
            }
            return null;
        });
    }
}
