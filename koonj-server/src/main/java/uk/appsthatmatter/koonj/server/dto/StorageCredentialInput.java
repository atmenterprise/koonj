package uk.appsthatmatter.koonj.server.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Secret values for one of the connector's credential kinds, such as {@code {"kind": "access-keys", "fields":
 * {"accessKeyId": ..., "secretAccessKey": ...}}}. Older clients may send {@code accessKeyId} and
 * {@code secretAccessKey} directly, which means the {@code access-keys} kind. Write-only.
 */
public record StorageCredentialInput(
        @Size(max = 64) @Pattern(regexp = "[a-z0-9][a-z0-9-]*") String kind,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) @Schema(accessMode = Schema.AccessMode.WRITE_ONLY)
        Map<String, String> fields,
        @Size(max = 256) @Pattern(regexp = "[!-~]+")
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) @Schema(accessMode = Schema.AccessMode.WRITE_ONLY)
        String accessKeyId,
        @Size(max = 4096) @Pattern(regexp = "[!-~]+")
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) @Schema(accessMode = Schema.AccessMode.WRITE_ONLY)
        String secretAccessKey) {
    public static final String ACCESS_KEYS = "access-keys";
    private static final int MAX_FIELDS = 16;
    private static final int MAX_VALUE = 16384;

    public StorageCredentialInput(String accessKeyId, String secretAccessKey) {
        this(null, null, accessKeyId, secretAccessKey);
    }

    public static StorageCredentialInput of(String kind, Map<String, String> fields) {
        return new StorageCredentialInput(kind, fields, null, null);
    }

    /** The credential kind, after mapping legacy access keys. */
    public String resolvedKind() {
        if (accessKeyId != null || secretAccessKey != null) {
            if (kind != null && !ACCESS_KEYS.equals(kind) || fields != null) {
                throw new IllegalArgumentException("Send either credential fields or access keys");
            }
            return ACCESS_KEYS;
        }
        if (kind == null) throw new IllegalArgumentException("Select a credential kind");
        return kind;
    }

    /** The submitted values, after mapping legacy access keys. */
    public Map<String, String> resolvedFields() {
        var values = new LinkedHashMap<String, String>();
        if (resolvedKind().equals(ACCESS_KEYS) && fields == null) {
            if (accessKeyId == null || accessKeyId.isBlank() || secretAccessKey == null || secretAccessKey.isBlank()) {
                throw new IllegalArgumentException("Enter the storage access key ID and secret access key");
            }
            values.put("accessKeyId", accessKeyId);
            values.put("secretAccessKey", secretAccessKey);
            return values;
        }
        if (fields == null || fields.isEmpty() || fields.size() > MAX_FIELDS) {
            throw new IllegalArgumentException("Enter the credential fields");
        }
        fields.forEach((name, value) -> {
            if (name == null || !name.matches("[A-Za-z][A-Za-z0-9_-]{0,63}") || value == null || value.length() > MAX_VALUE) {
                throw new IllegalArgumentException("Credential fields have invalid names or values");
            }
            if (!value.isEmpty()) values.put(name, value);
        });
        return values;
    }

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object ignored) {
        throw new IllegalArgumentException("Unsupported storage credential field");
    }

    @Override public String toString() { return "StorageCredentialInput[redacted]"; }
}
