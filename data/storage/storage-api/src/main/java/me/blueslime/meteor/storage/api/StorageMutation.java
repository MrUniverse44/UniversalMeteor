package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.serialization.api.DataValue;
import java.math.BigDecimal;
import java.util.*;

/** Conditional atomic single-document mutation. All changes either commit together or none do. */
public record StorageMutation(
    OptionalLong expectedRevision,
    StoragePredicate condition,
    List<Operation> operations
) {
    public StorageMutation {
        Objects.requireNonNull(expectedRevision);
        Objects.requireNonNull(condition);
        operations = List.copyOf(operations);
        if (expectedRevision.isPresent() && expectedRevision.getAsLong() < 1
            || operations.isEmpty()) {
            throw new IllegalArgumentException("Invalid mutation");
        }
    }

    public sealed interface Operation
        permits SetValue,
        Unset,
        Increment,
        AddUnique,
        RemoveValue,
        SetPath,
        UnsetPath,
        IncrementPath {
        String key();
    }

    private static void mutable(String key) {
        if (Objects.requireNonNull(key).isBlank() || key.equals("_id")) {
            throw new IllegalArgumentException("Identity cannot be mutated");
        }
    }

    public record SetValue(
        String key,
        DataValue value
    ) implements Operation {
        public SetValue {
            mutable(key);
            Objects.requireNonNull(value);
        }
    }

    public record Unset(
        String key
    ) implements Operation {
        public Unset {
            mutable(key);
        }
    }

    public record Increment(
        String key,
        BigDecimal amount
    ) implements Operation {
        public Increment {
            mutable(key);
            Objects.requireNonNull(amount);
        }
    }

    public record AddUnique(
        String key,
        DataValue value
    ) implements Operation {
        public AddUnique {
            mutable(key);
            Objects.requireNonNull(value);
        }
    }

    public record RemoveValue(
        String key,
        DataValue value
    ) implements Operation {
        public RemoveValue {
            mutable(key);
            Objects.requireNonNull(value);
        }
    }

    public record SetPath(
        StoragePath path,
        DataValue value
    ) implements Operation {
        public SetPath {
            Objects.requireNonNull(path);
            mutable(path.root());
            Objects.requireNonNull(value);
        }

        public String key() {
            return path.root();
        }
    }

    public record UnsetPath(
        StoragePath path
    ) implements Operation {
        public UnsetPath {
            Objects.requireNonNull(path);
            mutable(path.root());
        }

        public String key() {
            return path.root();
        }
    }

    public record IncrementPath(
        StoragePath path,
        BigDecimal amount
    ) implements Operation {
        public IncrementPath {
            Objects.requireNonNull(path);
            mutable(path.root());
            Objects.requireNonNull(amount);
        }

        public String key() {
            return path.root();
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private OptionalLong expected = OptionalLong.empty();
        private StoragePredicate condition = StoragePredicate.all();
        private final List<Operation> ops = new ArrayList<>();

        public Builder expectRevision(long revision) {
            expected = OptionalLong.of(revision);
            return this;
        }

        public Builder when(StoragePredicate condition) {
            this.condition = Objects.requireNonNull(condition);
            return this;
        }

        public <T> Builder set(StorageField<T> field, T value) {
            ops.add(new SetValue(field.key(), field.encode(value)));
            return this;
        }

        public Builder unset(StorageField<?> field) {
            ops.add(new Unset(field.key()));
            return this;
        }

        public Builder increment(StorageField<? extends Number> field, BigDecimal value) {
            ops.add(new Increment(field.key(), value));
            return this;
        }

        public Builder increment(StorageField<? extends Number> field, long value) {
            return increment(field, BigDecimal.valueOf(value));
        }

        public <T> Builder addUnique(StorageField<List<T>> field, T value) {
            ops.add(new AddUnique(field.key(), arrayItem(field, value)));
            return this;
        }

        public <T> Builder removeValue(StorageField<List<T>> field, T value) {
            ops.add(new RemoveValue(field.key(), arrayItem(field, value)));
            return this;
        }

        private static <T> DataValue arrayItem(StorageField<List<T>> field, T value) {
            if (field.encode(List.of(value)) instanceof DataValue.ArrayValue a
                && a.values().size() == 1) {
                return a.values().getFirst();
            }
            throw new IllegalArgumentException("Not an array codec");
        }

        public Builder set(StoragePath path, DataValue value) {
            ops.add(new SetPath(path, value));
            return this;
        }

        public Builder unset(StoragePath path) {
            ops.add(new UnsetPath(path));
            return this;
        }

        public Builder increment(StoragePath path, BigDecimal value) {
            ops.add(new IncrementPath(path, value));
            return this;
        }

        public Builder increment(StoragePath path, long value) {
            return increment(path, BigDecimal.valueOf(value));
        }

        public StorageMutation build() {
            return new StorageMutation(expected, condition, ops);
        }
    }
}
