package uk.appsthatmatter.koonj.server.storageauth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.services.s3.model.S3Exception;

public final class StorageSdkErrors implements ExecutionInterceptor {
    public static final StorageSdkErrors S3 = new StorageSdkErrors(null);
    public static final String COMMUNICATION_FAILURE = "Could not communicate with the S3 endpoint";
    private static final Logger LOG = LoggerFactory.getLogger(StorageSdkErrors.class);

    private final String credentialError;

    private StorageSdkErrors(String credentialError) {
        this.credentialError = credentialError;
    }

    static StorageSdkErrors credentials(String message) {
        return new StorageSdkErrors(message);
    }

    @Override
    public Throwable modifyException(Context.FailedExecution context, ExecutionAttributes attributes) {
        Throwable failure = context.exception();
        if (credentialError != null) return new StorageCredentialException(credentialError);
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof StorageCredentialException) return cause;
        }
        if (failure instanceof S3Exception s3) {
            var builder = S3Exception.builder().statusCode(s3.statusCode())
                    .message("S3 request failed with HTTP " + s3.statusCode());
            if (s3.awsErrorDetails() != null && "RestoreAlreadyInProgress".equals(s3.awsErrorDetails().errorCode())) {
                builder.awsErrorDetails(AwsErrorDetails.builder().errorCode("RestoreAlreadyInProgress").build());
            }
            return builder.build();
        }
        // The replacement keeps no cause, so record what actually failed (timeouts, pool exhaustion, resets).
        LOG.warn("{} request={} cause={}", COMMUNICATION_FAILURE,
                context.request().getClass().getSimpleName(), describe(failure));
        return SdkClientException.create(COMMUNICATION_FAILURE);
    }

    static String describe(Throwable failure) {
        var chain = new StringBuilder();
        for (Throwable cause = failure; cause != null && chain.length() < 1024; cause = cause.getCause()) {
            if (!chain.isEmpty()) chain.append(" <- ");
            chain.append(cause.getClass().getSimpleName());
            if (cause.getMessage() != null) chain.append(": ").append(cause.getMessage().lines().findFirst().orElse(""));
            if (cause.getCause() == cause) break;
        }
        return chain.toString();
    }
}
