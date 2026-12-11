package uk.appsthatmatter.koonj.server.service;

import software.amazon.awssdk.core.exception.SdkException;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.credential.CredentialUnavailableException;

import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;

final class StorageErrors {
    private StorageErrors() {}

    static String describe(Exception failure) {
        // Connector messages are written to be shown: they carry no provider details or credentials.
        if (failure instanceof StorageException storage) return storage.getMessage();
        if (failure instanceof CredentialUnavailableException credentials) return credentials.getMessage();
        if (failure instanceof SdkException) return "Could not communicate with AWS";
        if (failure instanceof org.springframework.dao.DataAccessException) return "Could not persist job or catalog data";
        if (failure instanceof AccessDeniedException denied) return "Access denied: " + denied.getFile();
        if (failure instanceof NoSuchFileException missing) return "File or path not found: " + missing.getFile();
        String message = failure.getMessage();
        return message == null ? failure.getClass().getSimpleName() : message;
    }
}
