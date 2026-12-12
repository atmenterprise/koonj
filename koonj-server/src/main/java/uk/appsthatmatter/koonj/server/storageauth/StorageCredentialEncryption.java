package uk.appsthatmatter.koonj.server.storageauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Component
public class StorageCredentialEncryption {
    /** Version 1 envelopes hold S3 access keys and bind the legacy provider type and S3 settings. */
    private static final int FORMAT_V1 = 1;
    /** Version 2 envelopes hold the fields of any connector credential kind. */
    private static final int FORMAT_V2 = 2;
    private static final int KEY_BYTES = 32;
    private static final String PURPOSE = "koonj-storage-credential-v1";
    private static final String PURPOSE_V2 = "koonj-storage-credential-v2";
    private final ObjectMapper json;
    private final AwsKmsWrappingKeys kms;
    private final String provider;
    private final String activeLocalKey;
    private final Map<String, SecretKeySpec> localKeys;
    private final SecureRandom random = new SecureRandom();

    StorageCredentialEncryption(ObjectMapper json, AwsKmsWrappingKeys kms,
            @Value("${KOONJ_STORAGE_KEY_PROVIDER:disabled}") String provider,
            @Value("${KOONJ_STORAGE_LOCAL_ACTIVE_KEY:}") String activeLocalKey,
            @Value("${KOONJ_STORAGE_LOCAL_KEYS:}") String localKeys) {
        this.json = json;
        this.kms = kms;
        this.provider = provider;
        this.activeLocalKey = activeLocalKey;
        this.localKeys = parseKeys(localKeys);
        if (!List.of("disabled", "local", "aws-kms").contains(provider)
                || ("local".equals(provider) && !this.localKeys.containsKey(activeLocalKey))
                || ("aws-kms".equals(provider) && !kms.configured())) {
            throw new IllegalArgumentException("Configure a valid storage credential wrapping key provider");
        }
    }

    public boolean enabled() { return !"disabled".equals(provider); }

    /** Encrypts the fields of {@code target.credentialKind()} into a version 2 envelope bound to {@code target}. */
    public byte[] encrypt(CredentialTarget target, Map<String, String> fields) {
        return encrypt(target, fields, FORMAT_V2);
    }

    /** Writes an envelope in {@code format}. Version 1 is only written by tests, to check upgrades still decrypt. */
    byte[] encrypt(CredentialTarget target, Map<String, String> fields, int format) {
        requireEnabled();
        byte[] plaintext = null;
        byte[] dataKey = null;
        try {
            UUID revision = UUID.randomUUID();
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            String wrappingKey;
            byte[] wrappedKey;
            if ("aws-kms".equals(provider)) {
                var generated = kms.generate(context(target, revision, format));
                dataKey = generated.plaintext();
                wrappedKey = generated.wrapped();
                wrappingKey = generated.keyId();
            } else {
                dataKey = new byte[KEY_BYTES];
                random.nextBytes(dataKey);
                wrappingKey = "local:" + activeLocalKey;
                wrappedKey = localWrap(Cipher.ENCRYPT_MODE, activeLocalKey, dataKey);
            }
            if (format == FORMAT_V2 && target.credentialKind() == null) {
                throw new StorageCredentialException("Select a credential kind");
            }
            var values = json.createObjectNode();
            new java.util.TreeMap<>(fields).forEach(values::put);
            plaintext = json.writeValueAsBytes(values);
            byte[] ciphertext = payload(Cipher.ENCRYPT_MODE, target, format, revision, nonce, dataKey, plaintext);
            return json.writeValueAsBytes(new Envelope(format, revision, wrappingKey, wrappedKey, nonce, ciphertext));
        } catch (GeneralSecurityException | IOException failure) {
            throw new StorageCredentialException("Could not encrypt the storage credential");
        } finally {
            clear(plaintext);
            clear(dataKey);
        }
    }

    CredentialSnapshot decrypt(CredentialTarget target, byte[] encoded) {
        requireEnabled();
        byte[] plaintext = null;
        byte[] dataKey = null;
        try {
            Envelope envelope = json.readValue(encoded, Envelope.class);
            if (envelope == null || (envelope.version() != FORMAT_V1 && envelope.version() != FORMAT_V2)
                    || envelope.revision() == null
                    || envelope.keyId() == null || envelope.nonce() == null || envelope.nonce().length != 12
                    || envelope.wrappedKey() == null || envelope.ciphertext() == null) {
                throw new StorageCredentialException("Stored storage credential has an invalid envelope");
            }
            String key = envelope.keyId();
            dataKey = key.startsWith("local:")
                    ? localWrap(Cipher.DECRYPT_MODE, key.substring("local:".length()), envelope.wrappedKey())
                    : kms.unwrap(key, envelope.wrappedKey(), context(target, envelope.revision(), envelope.version()));
            plaintext = payload(Cipher.DECRYPT_MODE, target, envelope.version(), envelope.revision(), envelope.nonce(),
                    dataKey, envelope.ciphertext());
            var values = new java.util.HashMap<String, String>();
            json.readTree(plaintext).properties().forEach(field -> values.put(field.getKey(), field.getValue().asText()));
            // Version 1 envelopes always hold S3 access keys.
            String kind = envelope.version() == FORMAT_V1 ? SecretProvider.ACCESS_KEYS : target.credentialKind();
            return new CredentialSnapshot(envelope.revision().toString(), kind, values, null);
        } catch (GeneralSecurityException | IOException | IllegalArgumentException failure) {
            throw new StorageCredentialException("Could not decrypt the storage credential for this connection");
        } finally {
            clear(plaintext);
            clear(dataKey);
        }
    }

    private byte[] payload(int operation, CredentialTarget target, int format, UUID revision, byte[] nonce, byte[] key,
                           byte[] data) throws GeneralSecurityException, IOException {
        if (key.length != KEY_BYTES) throw new GeneralSecurityException();
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(operation, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(format == FORMAT_V1 ? legacyBinding(target, revision) : binding(target, revision));
        return cipher.doFinal(data);
    }

    private static byte[] binding(CredentialTarget target, UUID revision) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var output = new DataOutputStream(buffer)) {
            output.writeUTF(PURPOSE_V2);
            output.writeUTF(target.project().toString());
            output.writeUTF(target.connection().toString());
            output.writeUTF(target.connectorId());
            output.writeUTF(Objects.toString(target.preset(), ""));
            output.writeUTF(target.location());
            output.writeUTF(Objects.toString(target.endpoint(), ""));
            output.writeUTF(target.optionsDigest());
            output.writeUTF(target.credentialKind());
            output.writeUTF(revision.toString());
        }
        return buffer.toByteArray();
    }

    /** The binding of version 1 envelopes, which only held S3 access keys. */
    private static byte[] legacyBinding(CredentialTarget target, UUID revision) throws IOException {
        if (target.legacyProvider() == null) throw new IOException("Version 1 credentials need a legacy provider");
        var buffer = new ByteArrayOutputStream();
        try (var output = new DataOutputStream(buffer)) {
            output.writeUTF(PURPOSE);
            output.writeUTF(target.project().toString());
            output.writeUTF(target.connection().toString());
            output.writeUTF(target.legacyProvider().name());
            output.writeUTF(target.location());
            output.writeUTF(Objects.toString(target.endpoint(), ""));
            output.writeUTF(target.region());
            output.writeUTF(Objects.toString(target.prefix(), ""));
            output.writeBoolean(target.pathStyle());
            output.writeUTF(revision.toString());
        }
        return buffer.toByteArray();
    }

    private byte[] localWrap(int operation, String keyId, byte[] data) throws GeneralSecurityException {
        SecretKeySpec key = localKeys.get(keyId);
        if (key == null) throw new StorageCredentialException("The credential wrapping key is unavailable");
        // This is the explicit RFC 3394 transformation for the AESWrap alias used by existing envelopes.
        var cipher = Cipher.getInstance("AES/KW/NoPadding");
        cipher.init(operation, key);
        return cipher.doFinal(data);
    }

    private static Map<String, String> context(CredentialTarget target, UUID revision, int format) {
        return Map.of("purpose", format == FORMAT_V1 ? PURPOSE : PURPOSE_V2, "project", target.project().toString(),
                "connection", target.connection().toString(), "revision", revision.toString());
    }

    private void requireEnabled() {
        if (!enabled()) throw new StorageCredentialException("Encrypted storage credentials are disabled for this deployment");
    }

    private static Map<String, SecretKeySpec> parseKeys(String configuration) {
        if (configuration.isBlank()) return Map.of();
        var keys = new HashMap<String, SecretKeySpec>();
        for (String entry : configuration.split(",", -1)) {
            String[] parts = entry.strip().split(":", 2);
            byte[] decoded = null;
            try {
                if (parts.length != 2 || !parts[0].matches("[A-Za-z0-9_-]{1,40}") || keys.containsKey(parts[0])) {
                    throw new IllegalArgumentException();
                }
                decoded = Base64.getDecoder().decode(parts[1]);
                if (decoded.length != KEY_BYTES) throw new IllegalArgumentException();
                keys.put(parts[0], new SecretKeySpec(decoded, "AES"));
            } catch (IllegalArgumentException failure) {
                throw new IllegalArgumentException("Local storage wrapping keys require unique IDs and Base64-encoded 32-byte keys");
            } finally {
                clear(decoded);
            }
        }
        return Map.copyOf(keys);
    }

    private static void clear(byte[] value) {
        if (value != null) Arrays.fill(value, (byte) 0);
    }

    private record Envelope(int version, UUID revision, String keyId, byte[] wrappedKey, byte[] nonce, byte[] ciphertext) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Envelope envelope
                    && version == envelope.version
                    && Objects.equals(revision, envelope.revision)
                    && Objects.equals(keyId, envelope.keyId)
                    && Arrays.equals(wrappedKey, envelope.wrappedKey)
                    && Arrays.equals(nonce, envelope.nonce)
                    && Arrays.equals(ciphertext, envelope.ciphertext);
        }

        @Override
        public int hashCode() {
            return Objects.hash(version, revision, keyId,
                    Arrays.hashCode(wrappedKey), Arrays.hashCode(nonce), Arrays.hashCode(ciphertext));
        }

        @Override public String toString() { return "Storage credential envelope"; }
    }
}
