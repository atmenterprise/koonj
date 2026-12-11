package uk.appsthatmatter.koonj.server.connectorruntime;

import uk.appsthatmatter.koonj.server.entity.StorageConnection;

/** Lets tests in other packages apply the startup migration to one connection. */
public final class ConnectorMigrationAccess {
    private ConnectorMigrationAccess() {}

    public static void migrate(StorageConnection connection) {
        ConnectorMigration.migrate(connection);
    }
}
