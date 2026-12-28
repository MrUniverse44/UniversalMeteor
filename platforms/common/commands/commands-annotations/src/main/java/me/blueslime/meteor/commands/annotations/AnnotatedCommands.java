package me.blueslime.meteor.commands.annotations;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import java.lang.invoke.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.*;

/**
 * Java annotation ergonomics on the existing immutable runtime. Analysis occurs exactly once at
 * declaration compilation. Each execution uses a prebound MethodHandle and typed keys.
 * Factories/instances are caller-owned, not globals. Register through an extension-owned scope.
 */
public final class AnnotatedCommands {
    private static final ClassValue<Optional<GeneratedExecutor>> GENERATED = new ClassValue<>() {
        @Override
        protected Optional<GeneratedExecutor> computeValue(Class<?> type) {
            String name = type.getName() + "__MeteorCommandExecutor";
            try {
                var companion = Class.forName(name, false, type.getClassLoader());
                if (companion.getClassLoader() != type.getClassLoader()
                    || !GeneratedExecutor.class.isAssignableFrom(companion)) {
                    throw new IllegalArgumentException(
                        "Invalid generated command companion: " + name
                    );
                }
                return Optional.of(
                    (GeneratedExecutor) companion.getConstructor().newInstance()
                );
            } catch (ClassNotFoundException missing) {
                return Optional.empty();
            } catch (ReflectiveOperationException ex) {
                throw new IllegalArgumentException(
                    "Cannot instantiate generated command companion: " + name,
                    ex
                );
            }
        }
    };
    private final ArgumentRegistry registry;
    private final Function<Class<?>, ?> factory;

    public AnnotatedCommands(ArgumentRegistry registry) {
        this(registry, AnnotatedCommands::construct);
    }

    public AnnotatedCommands(ArgumentRegistry registry, Function<Class<?>, ?> factory) {
        this.registry = Objects.requireNonNull(registry);
        this.factory = Objects.requireNonNull(factory);
    }

    /**
     * Convenience class factory for accessible no-arg constructors. Inject custom dependencies via
     * constructor overload.
     */
    private static Object construct(Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                .findConstructor(type, MethodType.methodType(void.class))
                .invoke();
        } catch (Error ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IllegalArgumentException(
                "Cannot construct " + type.getName() + "; supply an explicit factory",
                ex
            );
        }
    }

    public CommandRegistration register(CommandScope scope, Class<?>... types) {
        var definitions = new ArrayList<CommandDefinition>();
        for (var type : types) {
            definitions.add(compile(create(type)));
        }
        return scope.registerAll(definitions);
    }

    public CommandRegistration registerInstances(CommandScope scope, Object... instances) {
        return scope.registerAll(Arrays.stream(instances).map(this::compile).toList());
    }

    public CommandDefinition compile(Object root) {
        Objects.requireNonNull(root);
        var annotation = root.getClass().getAnnotation(Command.class);
        if (annotation == null) {
            throw new IllegalArgumentException(
                "Root requires @Command: " + root.getClass().getName()
            );
        }
        var node = compileNode(root, true, new HashSet<>(), new int[] { 0 });
        return new CommandDefinition(
            NamespacedKey.of(annotation.namespace(), node.literal()),
            node
        );
    }

    private Object create(Class<?> type) {
        Object value = Objects.requireNonNull(factory.apply(type), "Command factory returned null");
        if (!type.isInstance(value)) {
            throw new IllegalArgumentException("Wrong command factory type for " + type.getName());
        }
        return value;
    }

    private CommandNode compileNode(
        Object object,
        boolean root,
        Set<Class<?>> ancestors,
        int[] count
    ) {
        Class<?> type = object.getClass();
        if (++count[0] > 256 || ancestors.size() >= 32 || !ancestors.add(type)) {
            throw new IllegalArgumentException(
                "Command declaration exceeds tree budget or contains a class cycle"
            );
        }
        try {
            CommandNode.Builder node;
            Class<?>[] childTypes;
            if (root) {
                var a = type.getAnnotation(Command.class);
                node = configure(
                    a.value(),
                    a.aliases(),
                    a.description(),
                    a.permissions(),
                    a.sources()
                );
                childTypes = a.children();
            } else {
                var a = type.getAnnotation(Subcommand.class);
                if (a == null) {
                    throw new IllegalArgumentException(
                        "Child requires @Subcommand: " + type.getName()
                    );
                }
                node = configure(
                    a.value(),
                    a.aliases(),
                    a.description(),
                    a.permissions(),
                    a.sources()
                );
                childTypes = a.children();
            }
            var generated = GENERATED.get(type);
            if (generated.isPresent()) {
                node.executes(generated.orElseThrow().bind(object, registry));
            } else {
                Method method = null;
                for (var candidate : type.getDeclaredMethods()) {
                    if (candidate.isAnnotationPresent(Executor.class)) {
                        if (method != null) {
                            throw new IllegalArgumentException(
                                "Exactly one @Executor per node: " + type.getName()
                            );
                        }
                        method = candidate;
                    }
                }
                if (method != null) {
                    node.executes(bind(object, method));
                }
            }
            for (var childType : childTypes) {
                node.child(compileNode(create(childType), false, ancestors, count));
            }
            if (object instanceof CommandGroup group) {
                for (var child : Objects.requireNonNull(group.children())) {
                    node.child(compileNode(Objects.requireNonNull(child), false, ancestors, count));
                }
            }
            return node.build();
        } finally {
            ancestors.remove(type);
        }
    }

    private static CommandNode.Builder configure(
        String literal,
        String[] aliases,
        String description,
        String[] permissions,
        CommandSource.Kind[] kinds
    ) {
        if (kinds.length == 0) {
            throw new IllegalArgumentException("Empty allowed source set");
        }
        return CommandNode.literal(literal)
            .aliases(aliases)
            .description(description)
            .permission(permissions)
            .sources(kinds[0], Arrays.copyOfRange(kinds, 1, kinds.length));
    }

    private interface Value {
        Object read(CommandContext context);
    }

    private CommandEndpoint bind(Object owner, Method method) {
        if (Modifier.isStatic(method.getModifiers())
            || method.isSynthetic()
            || method.isBridge()
            || method.isVarArgs()) {
            throw new IllegalArgumentException(
                "Executor must be an instance method with fixed arguments: " + method
            );
        }
        if (method.getReturnType() != void.class
            && method.getReturnType() != CommandResult.class
            && method.getReturnType() != String.class) {
            throw new IllegalArgumentException(
                "Executor return type must be void, String or CommandResult: " + method
            );
        }
        var arguments = new ArrayList<Argument<?>>();
        var values = new ArrayList<Value>();
        for (var parameter : method.getParameters()) {
            Class<?> type = parameter.getType();
            if (parameter.isAnnotationPresent(CommandSender.class)) {
                if (type != CommandSource.class) {
                    throw new IllegalArgumentException(
                        "@CommandSender requires detached CommandSource"
                    );
                }
                values.add(CommandContext::source);
                continue;
            }
            if (type == CommandContext.class) {
                values.add(c -> c);
                continue;
            }
            values.add(argument(parameter, arguments));
        }
        MethodHandle handle;
        try {
            handle = MethodHandles.privateLookupIn(
                method.getDeclaringClass(),
                MethodHandles.lookup()
            )
                .unreflect(method)
                .bindTo(owner)
                .asSpreader(Object[].class, values.size())
                .asType(MethodType.methodType(Object.class, Object[].class));
        } catch (IllegalAccessException e) {
            throw new IllegalArgumentException("Executor inaccessible: " + method, e);
        }
        boolean returnsVoid = method.getReturnType() == void.class;
        var readers = List.copyOf(values);
        var lane = switch (method.getAnnotation(Executor.class).value()) {
        case SOURCE -> CommandExecution.source();
        case CALLER -> CommandExecution.caller();
        case ASYNC -> CommandExecution.async();
        case GLOBAL -> CommandExecution.target(ExecutionTarget.global());
        };
        return new CommandEndpoint(
            arguments,
            lane,
            context -> {
                Object[] args = new Object[readers.size()];
                for (int i = 0; i < args.length; i++) {
                    args[i] = readers.get(i).read(context);
                }
                Object returned;
                try {
                    returned = (Object) handle.invokeExact(args);
                } catch (Error ex) {
                    throw ex;
                } catch (Exception ex) {
                    throw ex;
                } catch (Throwable cause) {
                    throw new IllegalStateException("Command executor failed", cause);
                }
                if (returnsVoid) {
                    return CommandResult.success();
                }
                if (returned instanceof CommandResult result) {
                    return result;
                }
                if (returned instanceof String message) {
                    return CommandResult.success(message);
                }
                throw new IllegalStateException("Executor returned null");
            }
        );
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private Value argument(Parameter parameter, List<Argument<?>> arguments) {
        var javaType = parameter.getType();
        var actual = ArgumentRegistry.box(javaType);
        boolean wrapped = javaType == java.util.Optional.class;
        boolean optional = wrapped || parameter.isAnnotationPresent(OptionalArgument.class);
        if (wrapped) {
            if (!(parameter.getParameterizedType() instanceof ParameterizedType generic)
                || !(generic.getActualTypeArguments()[0] instanceof Class<?> t)) {
                throw new IllegalArgumentException(
                    "Optional argument requires a concrete generic value type"
                );
            }
            actual = t;
        } else if (optional && javaType.isPrimitive()) {
            throw new IllegalArgumentException("Optional primitive requires boxed type");
        }
        boolean greedy = parameter.isAnnotationPresent(Greedy.class);
        if (greedy && actual != String.class) {
            throw new IllegalArgumentException("Greedy argument must be String");
        }
        String name = parameter.isAnnotationPresent(Name.class)
            ? parameter.getAnnotation(Name.class).value()
            : parameter.getName();
        if (!parameter.isNamePresent() && !parameter.isAnnotationPresent(Name.class)) {
            throw new IllegalArgumentException("Use -parameters or @Name for command argument");
        }
        name = name.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
        var key = ArgumentKey.of(name, (Class) actual);
        String use = parameter.isAnnotationPresent(UseType.class)
            ? parameter.getAnnotation(UseType.class).value()
            : null;
        ArgumentType<Object> parser = (ArgumentType<Object>) registry.type((Class) actual, use);
        var listed = parameter.getAnnotation(Suggestions.class);
        var dynamic = parameter.getAnnotation(Suggestion.class);
        if (listed != null && dynamic != null) {
            throw new IllegalArgumentException("Choose one suggestion source per argument");
        }
        if (listed != null || dynamic != null) {
            ArgumentRegistry.Provider provider;
            if (dynamic != null) {
                provider = registry.provider(dynamic.value());
            } else {
                var candidates = Arrays.stream(listed.value())
                    .map(
                        text -> listed.tooltip().isEmpty()
                            ? ArgumentSuggestion.of(text)
                            : ArgumentSuggestion.of(
                                text,
                                listed.tooltip()
                            )
                    )
                    .toList();
                provider = (source, parsed, prefix) -> candidates;
            }
            var delegate = parser;
            parser = new ArgumentType<>() {
                public Object parse(String value) throws ArgumentParseException {
                    return delegate.parse(value);
                }

                public Object parse(
                    CommandSource source,
                    ArgumentValues parsed,
                    String value
                )
                    throws ArgumentParseException {
                    return delegate.parse(source, parsed, value);
                }

                public ArgumentSyntax syntax() {
                    return delegate.syntax();
                }

                public List<ArgumentSuggestion> suggestDetailed(
                    CommandSource source,
                    ArgumentValues parsed,
                    String prefix
                ) {
                    return provider.suggest(source, parsed, prefix);
                }
            };
        }
        arguments.add(
            new Argument<>(
                key,
                parser,
                !optional,
                greedy ? Argument.Mode.GREEDY : Argument.Mode.SINGLE
            )
        );
        return wrapped
            ? context -> context.optional(key)
            : optional
                ? context -> context.optional(key).orElse(null)
                : context -> context.argument(key);
    }
}
