package me.blueslime.meteor.configuration.yaml;

import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.configuration.api.ConfigPath;
import org.yaml.snakeyaml.comments.CommentLine;
import org.yaml.snakeyaml.comments.CommentType;
import org.yaml.snakeyaml.*;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.events.*;
import org.yaml.snakeyaml.nodes.*;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;

import java.io.StringReader;
import java.math.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Safe streaming-event SnakeYAML decoder and node-only encoder. JSON-compatible tree, YAML
 * 1.2-style scalar subset, string mapping keys, no Java object creation or alias graphs.
 */
public final class YamlFormat implements DocumentFormat {
    private static final Pattern BOOL = Pattern.compile("^(?:true|True|TRUE|false|False|FALSE)$");
    private static final Pattern NULL = Pattern.compile("^(?:~|null|Null|NULL)?$");
    private static final Pattern INT = Pattern.compile("^[-+]?(?:[0-9]+|0x[0-9a-fA-F]+|0o[0-7]+)$");
    private static final Pattern FLOAT = Pattern.compile(
        "^[-+]?(?:(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][-+]?[0-9]+)?|\\.(?:inf|Inf|INF|nan|NaN|NAN))$"
    );
    private static final Pattern FINITE = Pattern
        .compile("^[-+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][-+]?[0-9]+)?$");
    private static final Pattern SIMPLE_KEY = Pattern.compile("^[A-Za-z_][A-Za-z0-9_.-]*$");
    private final SerializationLimits limits;

    public YamlFormat() {
        this(SerializationLimits.DEFAULT);
    }

    public YamlFormat(SerializationLimits limits) {
        this.limits = Objects.requireNonNull(limits);
    }

    @Override
    public String name() {
        return "yaml";
    }

    @Override
    public SerializationLimits limits() {
        return limits;
    }

    private static final class CoreResolver extends Resolver {
        @Override
        protected void addImplicitResolvers() {
            addImplicitResolver(Tag.BOOL, YamlFormat.BOOL, "tTfF");
            addImplicitResolver(Tag.INT, YamlFormat.INT, "-+0123456789", Integer.MAX_VALUE);
            addImplicitResolver(Tag.FLOAT, YamlFormat.FLOAT, "-+0123456789.", Integer.MAX_VALUE);
            addImplicitResolver(Tag.NULL, YamlFormat.NULL, "~nN\0");
            addImplicitResolver(Tag.NULL, YamlFormat.NULL, null);
            addImplicitResolver(Tag.MERGE, MERGE, "<");
        }
    }

    /** SnakeYAML instances are not shared across threads or activations. */
    private Yaml yaml() {
        return yaml(false);
    }

    private Yaml yaml(boolean comments) {
        var loader = new LoaderOptions();
        loader.setAllowDuplicateKeys(false);
        loader.setProcessComments(comments);
        loader.setAllowRecursiveKeys(false);
        loader.setMaxAliasesForCollections(0);
        loader.setMergeOnCompose(false);
        loader.setNestingDepthLimit(limits.maxDepth());
        loader.setCodePointLimit(limits.maxCharacters());
        var dumper = new DumperOptions();
        dumper.setProcessComments(comments);
        dumper.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        dumper.setIndent(2);
        dumper.setSplitLines(false);
        dumper.setAllowUnicode(true);
        return new Yaml(
            new SafeConstructor(loader),
            new Representer(dumper),
            dumper,
            loader,
            new CoreResolver()
        );
    }

    @Override
    public DataValue decode(String text) {
        limits.checkText(text);
        try {
            var events = yaml().parse(new StringReader(text)).iterator();
            expect(next(events), Event.ID.StreamStart);
            Event event = next(events);
            if (event.is(Event.ID.StreamEnd)) {
                return DataValue.object();
            } // blank/comment-only
            expect(event, Event.ID.DocumentStart);
            var value = read(next(events), events, 1, limits.budget(), new CoreResolver());
            expect(next(events), Event.ID.DocumentEnd);
            expect(next(events), Event.ID.StreamEnd); // exactly one document
            return value;
        } catch (YAMLException | IllegalArgumentException e) {
            throw new SerializationException("Invalid or unsupported YAML document", e);
        }
    }

    private Event next(Iterator<Event> events) {
        if (!events.hasNext()) {
            throw new SerializationException("Unexpected end of YAML document");
        }
        return events.next();
    }

    private void expect(Event event, Event.ID id) {
        if (!event.is(id)) {
            throw new SerializationException("Expected YAML " + id);
        }
    }

    private DataValue read(
        Event event,
        Iterator<Event> events,
        int depth,
        SerializationLimits.Budget budget,
        CoreResolver resolver
    ) {
        budget.node(depth);
        checkNode(event);
        return switch (event) {
        case MappingStartEvent mapping -> {
            if (mapping.getTag() != null && !Tag.MAP.getValue().equals(mapping.getTag())) {
                throw unsupported();
            }
            var result = new LinkedHashMap<String, DataValue>();
            for (Event next = next(events); !next.is(Event.ID.MappingEnd); next = next(events)) {
                checkNode(next);
                if (!(next instanceof ScalarEvent key)) {
                    throw new SerializationException(
                        "YAML keys must be strings; quote numeric/reserved keys"
                    );
                }
                limits.checkScalar(key.getValue());
                if (!Tag.STR.equals(tag(key, resolver))) {
                    throw new SerializationException(
                        "YAML keys must be strings; quote numeric/reserved keys"
                    );
                }
                if (result.containsKey(key.getValue())) {
                    throw new SerializationException("Duplicate YAML mapping key");
                }
                result.put(
                    key.getValue(),
                    read(next(events), events, depth + 1, budget, resolver)
                );
            }
            yield DataValue.object(result);
        }
        case SequenceStartEvent sequence -> {
            if (sequence.getTag() != null && !Tag.SEQ.getValue().equals(sequence.getTag())) {
                throw unsupported();
            }
            var items = new ArrayList<DataValue>();
            for (Event next = next(events); !next.is(Event.ID.SequenceEnd); next = next(events)) {
                items.add(read(next, events, depth + 1, budget, resolver));
            }
            yield DataValue.array(items);
        }
        case ScalarEvent scalar -> scalar(scalar, resolver);
        default -> throw unsupported();
        };
    }

    private void checkNode(Event event) {
        if (event instanceof AliasEvent
            || event instanceof NodeEvent node && node.getAnchor() != null) {
            throw new SerializationException("YAML anchors and aliases are not supported");
        }
    }

    private Tag tag(ScalarEvent scalar, CoreResolver resolver) {
        return scalar.getTag() == null
            ? resolver.resolve(
                NodeId.scalar,
                scalar.getValue(),
                scalar.getImplicit().canOmitTagInPlainScalar()
            )
            : new Tag(scalar.getTag());
    }

    private DataValue scalar(ScalarEvent scalar, CoreResolver resolver) {
        String value = scalar.getValue();
        limits.checkScalar(value);
        Tag tag = tag(scalar, resolver);
        if (Tag.STR.equals(tag)) {
            return DataValue.string(value);
        }
        if (Tag.NULL.equals(tag) && NULL.matcher(value).matches()) {
            return DataValue.nil();
        }
        if (Tag.BOOL.equals(tag) && BOOL.matcher(value).matches()) {
            return DataValue.bool(value.equalsIgnoreCase("true"));
        }
        if (Tag.INT.equals(tag) && INT.matcher(value).matches()) {
            limits.checkNumber(value);
            var unsigned = value.startsWith("-") || value.startsWith("+") ? value.substring(1) : value;
            int radix = unsigned.startsWith("0x") ? 16 : unsigned.startsWith("0o") ? 8 : 10;
            var integer = new BigInteger(radix == 10 ? unsigned : unsigned.substring(2), radix);
            var decimal = DataValue.number(
                new BigDecimal(value.startsWith("-") ? integer.negate() : integer)
            );
            limits.checkNumber(decimal.literal());
            return decimal;
        }
        if (Tag.FLOAT.equals(tag) && FINITE.matcher(value).matches()) {
            limits.checkNumber(value);
            var decimal = DataValue.number(new BigDecimal(value));
            limits.checkNumber(decimal.literal());
            return decimal;
        }
        throw unsupported();
    }

    private static SerializationException unsupported() {
        return new SerializationException(
            "Unsupported YAML tag or scalar (only objects, arrays, strings, finite numbers, booleans and null)"
        );
    }

    @Override
    public String encode(DataValue value) {
        limits.validate(value);
        var writer = new BoundedTextWriter(limits.maxCharacters());
        try {
            yaml().serialize(write(value), writer);
        } catch (YAMLException e) {
            throw new SerializationException("Cannot encode YAML", e);
        }
        return writer.toString();
    }

    /**
     * Opt-in human-edited file support. Preserve comments by mapping key and unchanged sequence
     * slots. Validates the old text with the strict bounded decoder before composing nodes. Does
     * not promise byte-perfect formatting or relocation of comments from removed fields/moved
     * sequence items.
     */
    public String encodePreservingComments(DataValue.ObjectValue value, String previous) {
        return encodePreservingComments(value, previous, Map.of());
    }

    /** Override block comments attached to existing mapping keys (empty list removes comments). */
    public String encodePreservingComments(
        DataValue.ObjectValue value,
        String previous,
        Map<ConfigPath, List<String>> blockComments
    ) {
        limits.validate(value);
        Objects.requireNonNull(blockComments);
        var oldValue = decodeObject(previous);
        // A no-op save keeps exact bytes (except the file source's UTF-8 BOM normalization).
        if (oldValue.equals(value) && blockComments.isEmpty()) {
            return previous;
        }
        var parser = yaml(true);
        try {
            Node old = parser.compose(new StringReader(previous));
            Node replacement = write(value);
            if (old != null) {
                preserve(old, replacement, oldValue, value);
            }
            if (!blockComments.isEmpty()) {
                var keys = new HashMap<ConfigPath, Node>();
                collectKeys(replacement, List.of(), keys);
                for (var override : blockComments.entrySet()) {
                    var key = keys.get(override.getKey());
                    if (key == null) {
                        throw new IllegalArgumentException(
                            "Comment path does not exist: " + override.getKey()
                        );
                    }
                    var comments = new ArrayList<CommentLine>();
                    for (var line : List.copyOf(override.getValue())) {
                        limits.checkScalar(line);
                        if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
                            throw new IllegalArgumentException("One comment line expected");
                        }
                        comments.add(new CommentLine(null, null, " " + line, CommentType.BLOCK));
                    }
                    key.setBlockComments(comments);
                }
            }
            var writer = new BoundedTextWriter(limits.maxCharacters());
            parser.serialize(replacement, writer);
            String encoded = writer.toString();
            // Verify strict semantic round trip before touching persistent storage.
            if (!decodeObject(encoded).equals(value)) {
                throw new SerializationException(
                    "Comment-preserving YAML round trip changed values"
                );
            }
            return encoded;
        } catch (YAMLException | IllegalArgumentException ex) {
            throw new SerializationException("Cannot preserve YAML comments", ex);
        }
    }

    /**
     * Read the block comments attached to mapping keys. Comments on sequence items are not
     * path-addressable.
     */
    public Map<ConfigPath, List<String>> blockComments(String text) {
        decodeObject(text);
        var nodes = new LinkedHashMap<ConfigPath, Node>();
        var parser = yaml(true);
        try {
            var root = parser.compose(new StringReader(text));
            if (root != null) {
                collectKeys(root, List.of(), nodes);
            }
            var result = new LinkedHashMap<ConfigPath, List<String>>();
            nodes.forEach(
                (path, key) -> {
                    if (key.getBlockComments() == null) {
                        return;
                    }
                    var comments = key.getBlockComments().stream()
                        .filter(
                            comment -> comment.getCommentType() == CommentType.BLOCK
                        )
                        .map(CommentLine::getValue)
                        .map(
                            line -> line.startsWith(" ")
                                ? line.substring(1)
                                : line
                        )
                        .toList();
                    if (!comments.isEmpty()) {
                        result.put(path, comments);
                    }
                }
            );
            return Collections.unmodifiableMap(result);
        } catch (YAMLException ex) {
            throw new SerializationException("Cannot read YAML comments", ex);
        }
    }

    private static void collectKeys(Node node, List<String> parent, Map<ConfigPath, Node> keys) {
        if (!(node instanceof MappingNode mapping)) {
            return;
        }
        for (var pair : mapping.getValue()) {
            if (!(pair.getKeyNode() instanceof ScalarNode scalar)) {
                continue;
            }
            var segment = new ArrayList<>(parent);
            segment.add(scalar.getValue());
            // ConfigPath is nonempty. Legacy documents with empty key remain decodable but not
            // editable via this API.
            if (segment.stream().anyMatch(String::isEmpty) || segment.size() > 128) {
                continue;
            }
            keys.put(new ConfigPath(segment), pair.getKeyNode());
            collectKeys(pair.getValueNode(), segment, keys);
        }
    }

    private static void copyComments(Node old, Node replacement) {
        replacement.setBlockComments(old.getBlockComments());
        replacement.setInLineComments(old.getInLineComments());
        replacement.setEndComments(old.getEndComments());
    }

    private static void preserve(Node old, Node replacement, DataValue oldValue, DataValue value) {
        copyComments(old, replacement);
        if (old instanceof MappingNode mapping
            && replacement instanceof MappingNode next
            && oldValue instanceof DataValue.ObjectValue oldObject
            && value instanceof DataValue.ObjectValue object) {
            var previous = new HashMap<String, NodeTuple>();
            for (var entry : mapping.getValue()) {
                if (entry.getKeyNode() instanceof ScalarNode key) {
                    previous.put(key.getValue(), entry);
                }
            }
            for (var entry : next.getValue()) {
                var key = ((ScalarNode) entry.getKeyNode()).getValue();
                var before = previous.get(key);
                if (before == null) {
                    continue;
                }
                copyComments(before.getKeyNode(), entry.getKeyNode());
                preserve(
                    before.getValueNode(),
                    entry.getValueNode(),
                    oldObject.values().get(key),
                    object.values().get(key)
                );
            }
        } else if (old instanceof SequenceNode sequence
            && replacement instanceof SequenceNode next
            && oldValue instanceof DataValue.ArrayValue oldArray
            && value instanceof DataValue.ArrayValue array) {
            // Keep comments only on unchanged positions, not on unrelated reordered entries.
            for (int i = 0; i < Math.min(oldArray.values().size(), array.values().size()); i++) {
                if (oldArray.values().get(i).equals(array.values().get(i))) {
                    preserve(
                        sequence.getValue().get(i),
                        next.getValue().get(i),
                        oldArray.values().get(i),
                        array.values().get(i)
                    );
                }
            }
        }
    }

    private Node write(DataValue value) {
        return switch (value) {
        case DataValue.ObjectValue object -> {
            var tuples = new ArrayList<NodeTuple>();
            object.values()
                .forEach((key, child) -> tuples.add(new NodeTuple(key(key), write(child))));
            yield new MappingNode(Tag.MAP, tuples, DumperOptions.FlowStyle.BLOCK);
        }
        case DataValue.ArrayValue array ->
            new SequenceNode(
                Tag.SEQ,
                array.values().stream().map(this::write).toList(),
                DumperOptions.FlowStyle.BLOCK
            );
        case DataValue.StringValue string ->
            scalar(Tag.STR, string.value(), DumperOptions.ScalarStyle.DOUBLE_QUOTED);
        case DataValue.NumberValue number -> {
            String text = number.literal();
            yield scalar(
                INT.matcher(text).matches() ? Tag.INT : Tag.FLOAT,
                text,
                DumperOptions.ScalarStyle.PLAIN
            );
        }
        case DataValue.BooleanValue bool ->
            scalar(
                Tag.BOOL,
                Boolean.toString(bool.value()),
                DumperOptions.ScalarStyle.PLAIN
            );
        case DataValue.NullValue ignored ->
            scalar(Tag.NULL, "null", DumperOptions.ScalarStyle.PLAIN);
        };
    }

    private Node key(String key) {
        // Quote names that YAML 1.1 consumers could interpret as non-string values.
        boolean plain = SIMPLE_KEY.matcher(key).matches()
            && !Set.of("true", "false", "null", "yes", "no", "on", "off", "y", "n")
                .contains(key.toLowerCase(Locale.ROOT));
        return scalar(
            Tag.STR,
            key,
            plain ? DumperOptions.ScalarStyle.PLAIN : DumperOptions.ScalarStyle.DOUBLE_QUOTED
        );
    }

    private Node scalar(Tag tag, String value, DumperOptions.ScalarStyle style) {
        return new ScalarNode(tag, value, null, null, style);
    }
}
