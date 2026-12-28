package me.blueslime.meteor.serialization.json;

import com.google.gson.Strictness;
import com.google.gson.stream.*;
import me.blueslime.meteor.serialization.api.*;

import java.io.*;
import java.math.BigDecimal;
import java.util.*;

/** Strict streaming Gson adapter. Duplicates and trailing documents are rejected. */
public final class JsonFormat implements DocumentFormat {
    private final SerializationLimits limits;
    private final boolean pretty;

    public JsonFormat() {
        this(SerializationLimits.DEFAULT, false);
    }

    public JsonFormat(SerializationLimits limits, boolean pretty) {
        this.limits = Objects.requireNonNull(limits);
        this.pretty = pretty;
    }

    @Override
    public String name() {
        return "json";
    }

    @Override
    public SerializationLimits limits() {
        return limits;
    }

    @Override
    public DataValue decode(String text) {
        limits.checkText(text);
        try (var reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            reader.setNestingLimit(limits.maxDepth());
            var value = read(reader, 1, limits.budget());
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new SerializationException("Trailing JSON content");
            }
            return value;
        } catch (IOException | IllegalStateException | NumberFormatException e) {
            throw new SerializationException("Invalid JSON document", e);
        }
    }

    private DataValue read(JsonReader reader, int depth, SerializationLimits.Budget budget)
        throws IOException {
        budget.node(depth);
        return switch (reader.peek()) {
        case BEGIN_OBJECT -> {
            var map = new LinkedHashMap<String, DataValue>();
            reader.beginObject();
            while (reader.hasNext()) {
                var key = reader.nextName();
                limits.checkScalar(key);
                if (map.containsKey(key)) {
                    throw new SerializationException("Duplicate JSON object key");
                }
                map.put(key, read(reader, depth + 1, budget));
            }
            reader.endObject();
            yield DataValue.object(map);
        }
        case BEGIN_ARRAY -> {
            var list = new ArrayList<DataValue>();
            reader.beginArray();
            while (reader.hasNext()) {
                list.add(read(reader, depth + 1, budget));
            }
            reader.endArray();
            yield DataValue.array(list);
        }
        case STRING -> {
            var value = reader.nextString();
            limits.checkScalar(value);
            yield DataValue.string(value);
        }
        case NUMBER -> {
            var value = reader.nextString();
            limits.checkNumber(value);
            var number = DataValue.number(new BigDecimal(value));
            limits.checkNumber(number.literal());
            yield number;
        }
        case BOOLEAN -> DataValue.bool(reader.nextBoolean());
        case NULL -> {
            reader.nextNull();
            yield DataValue.nil();
        }
        default -> throw new SerializationException("Expected a JSON value");
        };
    }

    @Override
    public String encode(DataValue value) {
        limits.validate(value);
        var output = new BoundedTextWriter(limits.maxCharacters());
        try (var writer = new JsonWriter(output)) {
            writer.setStrictness(Strictness.STRICT);
            writer.setSerializeNulls(true);
            if (pretty) {
                writer.setIndent("  ");
            }
            write(writer, value);
        } catch (IOException | IllegalStateException e) {
            throw new SerializationException("Cannot encode JSON", e);
        }
        return output.toString();
    }

    private void write(JsonWriter writer, DataValue value) throws IOException {
        switch (value) {
        case DataValue.ObjectValue object -> {
            writer.beginObject();
            for (var entry : object.values().entrySet()) {
                writer.name(entry.getKey());
                write(writer, entry.getValue());
            }
            writer.endObject();
        }
        case DataValue.ArrayValue array -> {
            writer.beginArray();
            for (var child : array.values()) {
                write(writer, child);
            }
            writer.endArray();
        }
        case DataValue.StringValue string -> writer.value(string.value());
        case DataValue.NumberValue number -> writer.jsonValue(number.literal());
        case DataValue.BooleanValue bool -> writer.value(bool.value());
        case DataValue.NullValue ignored -> writer.nullValue();
        }
    }
}
