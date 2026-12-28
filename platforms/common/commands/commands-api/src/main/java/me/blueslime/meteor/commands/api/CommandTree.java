package me.blueslime.meteor.commands.api;

import java.util.*;

/**
 * Detached native-tree description: no classes, argument parsers, handler, source, or extension
 * references.
 */
public record CommandTree(
    String literal,
    List<String> aliases,
    String description,
    List<String> permissions,
    Set<CommandSource.Kind> sources,
    List<CommandTree> children,
    Optional<Endpoint> endpoint
) {
    public record Field(
        String name,
        ArgumentSyntax syntax,
        boolean required,
        Argument.Mode mode
    ) {
        public Field {
            Objects.requireNonNull(name);
            Objects.requireNonNull(syntax);
            Objects.requireNonNull(mode);
        }
    }

    public record Endpoint(
        List<Field> fields
    ) {
        public Endpoint {
            fields = List.copyOf(fields);
        }
    }

    public CommandTree {
        Objects.requireNonNull(literal);
        aliases = List.copyOf(aliases);
        Objects.requireNonNull(description);
        permissions = List.copyOf(permissions);
        sources = Set.copyOf(sources);
        children = List.copyOf(children);
        Objects.requireNonNull(endpoint);
    }

    public List<String> labels() {
        var names = new ArrayList<String>();
        names.add(literal);
        names.addAll(aliases);
        return List.copyOf(names);
    }

    public boolean allows(CommandSource source) {
        try {
            return source.isCurrent()
                && sources.contains(source.kind())
                && permissions.stream().allMatch(source::hasPermission);
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static CommandTree from(CommandNode node) {
        return new CommandTree(
            node.literal(),
            node.aliases(),
            node.description(),
            node.permissions(),
            node.sources(),
            node.children().stream().map(CommandTree::from).toList(),
            node.endpoint()
                .map(
                    endpoint -> new Endpoint(
                        endpoint.arguments().stream()
                            .map(
                                arg -> new Field(
                                    arg.key().name(),
                                    arg.type().syntax(),
                                    arg.required(),
                                    arg.mode()
                                )
                            )
                            .toList()
                    )
                )
        );
    }
}
