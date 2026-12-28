package me.blueslime.meteor.commands.api;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Literal tree. Explicit matching child takes precedence over parent arguments, even when denied.
 */
public final class CommandNode {
    private static final Pattern LABEL = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private final String literal, description;
    private final List<String> aliases, permissions;
    private final Set<CommandSource.Kind> sources;
    private final List<CommandNode> children;
    private final Map<String, CommandNode> childRoutes;
    private final CommandEndpoint endpoint;

    private CommandNode(Builder b) {
        literal = b.literal;
        description = b.description;
        aliases = List.copyOf(b.aliases);
        permissions = List.copyOf(b.permissions);
        sources = Set.copyOf(b.sources);
        children = List.copyOf(b.children);
        endpoint = b.endpoint;
        var map = new LinkedHashMap<String, CommandNode>();
        for (var child : children) {
            for (var route : child.labels()) {
                if (map.putIfAbsent(route, child) != null) {
                    throw new IllegalArgumentException("Duplicate child route: " + route);
                }
            }
        }
        childRoutes = Map.copyOf(map);
        if (endpoint == null && children.isEmpty()) {
            throw new IllegalArgumentException("Empty command node: " + literal);
        }
    }

    public static String normalizeLabel(String label) {
        var normalized = Objects.requireNonNull(label).toLowerCase(Locale.ROOT);
        if (!LABEL.matcher(normalized).matches()) {
            throw new IllegalArgumentException("Invalid command label: " + label);
        }
        return normalized;
    }

    public static Builder literal(String value) {
        return new Builder(normalizeLabel(value));
    }

    public String literal() {
        return literal;
    }

    public String description() {
        return description;
    }

    public List<String> aliases() {
        return aliases;
    }

    public List<String> labels() {
        var result = new ArrayList<String>();
        result.add(literal);
        result.addAll(aliases);
        return List.copyOf(result);
    }

    public List<String> permissions() {
        return permissions;
    }

    public Set<CommandSource.Kind> sources() {
        return sources;
    }

    public List<CommandNode> children() {
        return children;
    }

    public Optional<CommandNode> child(String name) {
        return Optional.ofNullable(childRoutes.get(name.toLowerCase(Locale.ROOT)));
    }

    public Optional<CommandEndpoint> endpoint() {
        return Optional.ofNullable(endpoint);
    }

    public static final class Builder {
        private final String literal;
        private String description = "";
        private final Set<String> aliases = new LinkedHashSet<>(),
            permissions = new LinkedHashSet<>();
        private Set<CommandSource.Kind> sources = EnumSet.allOf(CommandSource.Kind.class);
        private final List<CommandNode> children = new ArrayList<>();
        private CommandEndpoint endpoint;

        private Builder(String literal) {
            this.literal = literal;
        }

        public Builder aliases(String... values) {
            for (var value : values) {
                var label = normalizeLabel(value);
                if (label.equals(literal) || !aliases.add(label)) {
                    throw new IllegalArgumentException("Duplicate alias: " + label);
                }
            }
            return this;
        }

        public Builder description(String value) {
            description = Objects.requireNonNull(value);
            return this;
        }

        public Builder permission(String... values) {
            for (var value : values) {
                if (Objects.requireNonNull(value).isBlank()) {
                    throw new IllegalArgumentException("Blank permission");
                }
                permissions.add(value);
            }
            return this;
        }

        public Builder sources(CommandSource.Kind first, CommandSource.Kind... rest) {
            sources = EnumSet.of(first, rest);
            return this;
        }

        public Builder child(CommandNode value) {
            children.add(Objects.requireNonNull(value));
            return this;
        }

        public Builder executes(CommandEndpoint value) {
            if (endpoint != null) {
                throw new IllegalStateException("Endpoint already assigned");
            }
            endpoint = Objects.requireNonNull(value);
            return this;
        }

        public Builder executes(
            CommandExecution execution,
            CommandHandler handler,
            Argument<?>... arguments
        ) {
            return executes(CommandEndpoint.of(execution, handler, arguments));
        }

        public CommandNode build() {
            return new CommandNode(this);
        }
    }
}
