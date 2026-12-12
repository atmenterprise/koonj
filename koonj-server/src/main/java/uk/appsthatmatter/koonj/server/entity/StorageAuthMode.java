package uk.appsthatmatter.koonj.server.entity;

public enum StorageAuthMode {
    HOST_IDENTITY, AWS_DEFAULT_CHAIN, AWS_ASSUME_ROLE, SECRET_REF, ENCRYPTED_CREDENTIALS, MIGRATION_REQUIRED,
    /** An ambient identity declared by the connector, named by {@code StorageConnection.identityMode}. */
    CONNECTOR_IDENTITY
}
