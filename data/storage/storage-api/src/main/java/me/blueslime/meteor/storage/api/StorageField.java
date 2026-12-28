package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.serialization.api.*;
import java.util.*;

/** Literal top-level key. Codec defines type rather than unsafe Java casts or coercion. */
public record StorageField<T>(
    String key,
    Codec<T> codec,
    boolean required,
    boolean nullable,
    boolean identifier,
    boolean secondaryIdentifier,
    Optional<DataValue> defaultValue,
    boolean queryIndexed,
    UniquePolicy uniquePolicy,
    List<StoragePath> pathIndexes,
    boolean arrayIndexed
) {
    public StorageField {
        if (Objects.requireNonNull(key).isBlank() || key.length() > 256) {
            throw new IllegalArgumentException("Invalid storage key");
        }
        Objects.requireNonNull(codec);
        Objects.requireNonNull(defaultValue);
        Objects.requireNonNull(uniquePolicy);
        pathIndexes = List.copyOf(pathIndexes);
        if (pathIndexes.size() > 16
            || new HashSet<>(pathIndexes).size() != pathIndexes.size()
            || pathIndexes.stream().anyMatch(path -> !path.root().equals(key))) {
            throw new IllegalArgumentException("Invalid indexed paths");
        }
        if (identifier && (!pathIndexes.isEmpty() || arrayIndexed)
            || queryIndexed && (!pathIndexes.isEmpty() || arrayIndexed)) {
            throw new IllegalArgumentException(
                "Scalar identity/root index cannot also project object/array children"
            );
        }
        if (identifier && uniquePolicy != UniquePolicy.NONE) {
            throw new IllegalArgumentException("Primary identity is already unique");
        }
        if (identifier != key.equals("_id")
            || identifier
                && (!required
                    || nullable
                    || secondaryIdentifier
                    || defaultValue.isPresent())) {
            throw new IllegalArgumentException("Invalid storage identity field");
        }
        if (identifier && !queryIndexed) {
            throw new IllegalArgumentException("Identity index required");
        }
        if (defaultValue.isPresent()) {
            decodeValue(codec, nullable, defaultValue.get(), key);
        }
    }

    public StorageField(
        String key,
        Codec<T> codec,
        boolean required,
        boolean nullable,
        boolean identifier,
        boolean secondaryIdentifier,
        Optional<DataValue> defaultValue,
        boolean queryIndexed,
        UniquePolicy uniquePolicy
    ) {
        this(
            key,
            codec,
            required,
            nullable,
            identifier,
            secondaryIdentifier,
            defaultValue,
            queryIndexed,
            uniquePolicy,
            List.of(),
            false
        );
    }

    public StorageField(
        String key,
        Codec<T> codec,
        boolean required,
        boolean nullable,
        boolean identifier,
        boolean secondaryIdentifier,
        Optional<DataValue> defaultValue,
        boolean queryIndexed
    ) {
        this(
            key,
            codec,
            required,
            nullable,
            identifier,
            secondaryIdentifier,
            defaultValue,
            queryIndexed,
            UniquePolicy.NONE
        );
    }

    public StorageField<T> unique() {
        return new StorageField<>(
            key,
            codec,
            required,
            nullable,
            identifier,
            true,
            defaultValue,
            queryIndexed,
            UniquePolicy.EXACT,
            pathIndexes,
            arrayIndexed
        );
    }

    public StorageField<T> uniqueAlias() {
        return new StorageField<>(
            key,
            codec,
            required,
            nullable,
            identifier,
            true,
            defaultValue,
            queryIndexed || codec == Codecs.STRING,
            UniquePolicy.ALIAS,
            pathIndexes,
            arrayIndexed
        );
    }

    /**
     * Legacy constructor: index only intrinsically bounded scalar codecs and identity by default.
     */
    public StorageField(
        String key,
        Codec<T> codec,
        boolean required,
        boolean nullable,
        boolean identifier,
        boolean secondaryIdentifier,
        Optional<DataValue> defaultValue
    ) {
        this(
            key,
            codec,
            required,
            nullable,
            identifier,
            secondaryIdentifier,
            defaultValue,
            identifier
                || secondaryIdentifier && codec == Codecs.STRING
                || codec == Codecs.INT
                || codec == Codecs.LONG
                || codec == Codecs.BOOLEAN
                || codec == Codecs.UUID
        );
    }

    /** Native scalar query index. Remote engines enforce the documented bounded sort-key size. */
    public StorageField<T> indexed() {
        return new StorageField<>(
            key,
            codec,
            required,
            nullable,
            identifier,
            secondaryIdentifier,
            defaultValue,
            true,
            uniquePolicy,
            pathIndexes,
            arrayIndexed
        );
    }

    /** Use for large/unstructured fields that should not have an ordered scalar projection. */
    public StorageField<T> unindexed() {
        return new StorageField<>(
            key,
            codec,
            required,
            nullable,
            identifier,
            secondaryIdentifier,
            defaultValue,
            false,
            uniquePolicy,
            pathIndexes,
            arrayIndexed
        );
    }

    /** Project an explicitly selected scalar nested object path. Relative literal segments only. */
    public StorageField<T> indexPath(String... relative) {
        var path = new ArrayList<String>();
        path.add(key);
        path.addAll(List.of(relative));
        var indexes = new ArrayList<>(pathIndexes);
        indexes.add(new StoragePath(path));
        return new StorageField<>(
            key,
            codec,
            required,
            nullable,
            identifier,
            secondaryIdentifier,
            defaultValue,
            false,
            uniquePolicy,
            indexes,
            arrayIndexed
        );
    }

    /** Project exact scalar array membership (duplicates coalesced per document). */
    public StorageField<T> indexElements() {
        return new StorageField<>(
            key,
            codec,
            required,
            nullable,
            identifier,
            secondaryIdentifier,
            defaultValue,
            false,
            uniquePolicy,
            pathIndexes,
            true
        );
    }

    public static <T> StorageField<T> id(Codec<T> codec) {
        return new StorageField<>("_id", codec, true, false, true, false, Optional.empty());
    }

    public static <T> StorageField<T> required(String key, Codec<T> codec) {
        return new StorageField<>(key, codec, true, false, false, false, Optional.empty());
    }

    public static <T> StorageField<T> optional(String key, Codec<T> codec, DataValue defaultValue) {
        return new StorageField<>(
            key,
            codec,
            false,
            false,
            false,
            false,
            Optional.of(defaultValue)
        );
    }

    public static <T> StorageField<T> nullable(String key, Codec<T> codec) {
        return new StorageField<>(key, codec, false, true, false, false, Optional.empty());
    }

    public StorageField<T> secondary() {
        return new StorageField<>(
            key,
            codec,
            required,
            nullable,
            identifier,
            true,
            defaultValue,
            queryIndexed || codec == Codecs.STRING,
            uniquePolicy,
            pathIndexes,
            arrayIndexed
        );
    }

    public DataValue encode(T value) {
        if (value == null) {
            if (nullable) {
                return DataValue.nil();
            }
            throw new StorageException(StorageException.Code.CODEC, "Null field " + key);
        }
        try {
            var encoded = Objects.requireNonNull(codec.encode(value));
            if (identifier) {
                new StorageId(encoded);
            }
            return encoded;
        } catch (StorageException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new StorageException(StorageException.Code.CODEC, "Cannot encode " + key, ex);
        }
    }

    public T decode(DataValue value) {
        return decodeValue(codec, nullable, value, key);
    }

    private static <T> T decodeValue(
        Codec<T> codec,
        boolean nullable,
        DataValue value,
        String key
    ) {
        if (value == DataValue.nil() && nullable) {
            return null;
        }
        try {
            return codec.decode(value);
        } catch (RuntimeException ex) {
            throw new StorageException(StorageException.Code.CODEC, "Cannot decode " + key, ex);
        }
    }

    public StoragePredicate eq(T value) {
        return StoragePredicate.eq(this, value);
    }

    public StoragePredicate ne(T value) {
        return StoragePredicate.compare(this, StoragePredicate.Operator.NE, value);
    }

    public StoragePredicate gt(T value) {
        return StoragePredicate.compare(this, StoragePredicate.Operator.GT, value);
    }

    public StoragePredicate gte(T value) {
        return StoragePredicate.compare(this, StoragePredicate.Operator.GTE, value);
    }

    public StoragePredicate lt(T value) {
        return StoragePredicate.compare(this, StoragePredicate.Operator.LT, value);
    }

    public StoragePredicate lte(T value) {
        return StoragePredicate.compare(this, StoragePredicate.Operator.LTE, value);
    }

    public StoragePredicate exists() {
        return StoragePredicate.exists(this, true);
    }

    public StoragePredicate missing() {
        return StoragePredicate.exists(this, false);
    }

    public StoragePredicate isNull() {
        return StoragePredicate.isNull(this);
    }

    public StoragePredicate textEquals(String text, StoragePredicate.Case mode) {
        return StoragePredicate.text(this, StoragePredicate.TextMatch.EQUALS, text, mode);
    }

    public StoragePredicate textContains(String text, StoragePredicate.Case mode) {
        return StoragePredicate.text(this, StoragePredicate.TextMatch.CONTAINS, text, mode);
    }

    public StoragePredicate startsWith(String text, StoragePredicate.Case mode) {
        return StoragePredicate.text(this, StoragePredicate.TextMatch.STARTS_WITH, text, mode);
    }

    public StoragePredicate endsWith(String text, StoragePredicate.Case mode) {
        return StoragePredicate.text(this, StoragePredicate.TextMatch.ENDS_WITH, text, mode);
    }

    public StoragePredicate in(List<T> values) {
        return StoragePredicate.in(this, values);
    }

    public T read(DataValue.ObjectValue doc) {
        var stored = doc.get(key);
        if (stored.isPresent()) {
            return decode(stored.get());
        }
        if (defaultValue.isPresent()) {
            return decode(defaultValue.get());
        }
        if (!required && nullable) {
            return null;
        }
        throw new StorageException(StorageException.Code.VALIDATION, "Missing field " + key);
    }
}
