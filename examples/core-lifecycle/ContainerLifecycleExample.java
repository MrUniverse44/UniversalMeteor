import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.lifecycle.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Demonstrates lifecycle ordering and resource ownership with simulated database and player services. */
public final class ContainerLifecycleExample {
    record Config(
        String url
    ) {}

    static final class Database implements AutoCloseable {
        private final List<String> log;
        boolean closed;

        Database(List<String> log) {
            this.log = log;
            log.add("open database");
        }

        @Override
        public void close() {
            check(!closed, "Database was closed twice");
            closed = true;
            log.add("close database");
        }
    }

    private static void check(boolean predicate, String description) {
        if (!predicate) {
            throw new AssertionError(description);
        }
    }

    static void run(boolean fail) {
        var identity = MeteorIdentity.of("demo:backend", "4.0.0-SNAPSHOT");
        var configId = NamespacedKey.of("demo", "configuration");
        var dbId = NamespacedKey.of("demo", "storage");
        var playersId = NamespacedKey.of("demo", "players");
        var log = new ArrayList<String>();

        try (var registry = new ServiceContainer()) {
            var external = registry.register(String.class, "unrelated service");
            try (var lifecycle = LifecycleCoordinator.builder(identity)
                .add(
                    playersId,
                    new Lifecycle() {
                        @Override
                        public void start(LifecycleContext context) {
                            check(
                                !registry.require(Database.class).closed,
                                "Database unavailable"
                            );
                            log.add("start players");
                            context.defer(
                                "presence-listener",
                                () -> log.add("unregister presence listener")
                            );
                        }

                        @Override
                        public void stop(LifecycleContext context) {
                            check(
                                !registry.require(Database.class).closed,
                                "Database must outlive players"
                            );
                            log.add("stop players");
                        }
                    },
                    dbId
                )
                .add(
                    dbId,
                    new Lifecycle() {
                        @Override
                        public void start(LifecycleContext context)
                            throws Exception {
                            check(
                                registry.fetch(Config.class) != null,
                                "Configuration unavailable"
                            );
                            var db = context.own("connection", new Database(log));
                            context.own(
                                "database binding",
                                registry.register(Database.class, db)
                            );
                            if (fail) {
                                throw new IOException(
                                    "simulated connection initialization failure"
                                );
                            }
                        }

                        @Override
                        public void stop(LifecycleContext context) {
                            check(
                                registry.fetch(Config.class) != null,
                                "Configuration must outlive database"
                            );
                            log.add("stop storage");
                        }
                    },
                    configId
                )
                .add(
                    configId,
                    new Lifecycle() {
                        @Override
                        public void start(LifecycleContext context) {
                            context.own(
                                "configuration binding",
                                registry.register(
                                    Config.class,
                                    new Config("example")
                                )
                            );
                            log.add("start configuration");
                        }

                        @Override
                        public void stop(LifecycleContext context) {
                            check(
                                registry.fetch(Database.class) == null,
                                "Database registration leaked"
                            );
                            log.add("stop configuration");
                        }
                    }
                )
                .build()) {
                if (fail) {
                    try {
                        lifecycle.start();
                        throw new AssertionError("Expected startup failure");
                    } catch (LifecycleException expected) {
                        check(expected.getCause() instanceof IOException, "Original failure lost");
                        check(lifecycle.state() == LifecycleState.FAILED, "Expected failed state");
                    }
                    check(
                        log.equals(
                            List.of(
                                "start configuration",
                                "open database",
                                "stop storage",
                                "close database",
                                "stop configuration"
                            )
                        ),
                        "Incorrect rollback: " + log
                    );
                } else {
                    lifecycle.start();
                    lifecycle.stop();
                    check(
                        log.equals(
                            List.of(
                                "start configuration",
                                "open database",
                                "start players",
                                "stop players",
                                "unregister presence listener",
                                "stop storage",
                                "close database",
                                "stop configuration"
                            )
                        ),
                        "Incorrect teardown: " + log
                    );
                }
                check(registry.find(Config.class).isEmpty(), "Configuration handle leaked");
                check(registry.find(Database.class).isEmpty(), "Database handle leaked");
                check(
                    registry.fetch(String.class).equals("unrelated service"),
                    "Other service was affected"
                );
            }
            external.close();
        }
        System.out.println(
            (fail ? "Rollback" : "Normal lifecycle") + " with real ServiceContainer: OK"
        );
    }

    public static void main(String[] args) {
        run(false);
        run(true);
    }
}
