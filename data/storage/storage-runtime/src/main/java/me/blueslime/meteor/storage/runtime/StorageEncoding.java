package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.serialization.json.JsonFormat;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Versioned strict neutral JSON payload. DB indexes use a stable SHA-256 scalar key. */
public final class StorageEncoding {
    public static final long MAX_SCAN_BYTES = 64L * 1024 * 1024;
    public static final int MAX_DOCUMENT_BYTES = 8 * 1024 * 1024;
    private final StorageSchema schema;
    private final JsonFormat format;

    public StorageEncoding(StorageSchema schema, StorageLimits limits) {
        this.schema = Objects.requireNonNull(schema);
        format = new JsonFormat(limits.documentLimits(), false);
    }

    public static String hash(String s) {
        try {
            return HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest(s.getBytes(StandardCharsets.UTF_8))
                );
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    public static String collectionKey(StorageSchema s) {
        return hash(s.collection().toString());
    }

    public String key(StorageId id) {
        try {
            return hash(format.encode(id.value()));
        } catch (RuntimeException ex) {
            throw new StorageException(StorageException.Code.VALIDATION, "Invalid identity", ex);
        }
    }

    public String encode(DataValue.ObjectValue data) {
        try {
            schema.validate(data);
            String json = format.encode(data);
            if (bytes(json) > MAX_DOCUMENT_BYTES) {
                throw new StorageException(
                    StorageException.Code.CAPACITY,
                    "Native document byte limit"
                );
            }
            return json;
        } catch (StorageException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new StorageException(StorageException.Code.CODEC, "Cannot encode document", ex);
        }
    }

    public StorageDocument decode(String hash, long revision, String payload) {
        try {
            if (bytes(payload) > MAX_DOCUMENT_BYTES) {
                throw new IllegalArgumentException("Native document byte limit");
            }
            var data = Codecs.OBJECT.decode(format.decode(payload));
            var id = schema.validate(data);
            if (!key(id).equals(hash)) {
                throw new IllegalArgumentException("Identity hash mismatch");
            }
            return new StorageDocument(id, revision, data);
        } catch (RuntimeException ex) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Invalid persisted document",
                ex
            );
        }
    }

    public static long bytes(String value) {
        return Objects.requireNonNull(value).getBytes(StandardCharsets.UTF_8).length;
    }

    public static long addScanBytes(long total, String payload) {
        long n = total + bytes(payload);
        if (n > MAX_SCAN_BYTES) {
            throw new StorageException(
                StorageException.Code.CAPACITY,
                "Remote query scan byte limit"
            );
        }
        return n;
    }
}
