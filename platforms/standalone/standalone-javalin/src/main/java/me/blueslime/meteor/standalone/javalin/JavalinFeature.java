package me.blueslime.meteor.standalone.javalin;

import io.javalin.Javalin;
import io.javalin.config.JavalinConfig;
import io.javalin.http.util.AsyncExecutor;
import io.javalin.util.Util;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.standalone.core.StandaloneContext;
import me.blueslime.meteor.standalone.core.StandaloneFeature;
import org.eclipse.jetty.server.handler.GracefulHandler;
import org.eclipse.jetty.util.component.Graceful;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Native HTTP feature for an embedded Standalone host.
 * Registers one Javalin instance per host and retires its HTTP requests
 * before dependent application services are released.
 */
public final class JavalinFeature {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:standalone-javalin");

    private JavalinFeature() {}

    @FunctionalInterface
    public interface Configuration {
        /**
         * Configures Javalin before its server is started.
         * Dependencies declared on this feature are available through the context.
         */
        void configure(StandaloneContext context, JavalinConfig config);
    }

    /**
     * Creates an HTTP feature for an existing Standalone host.
     *
     * <p>Routes, native plugins, Jetty settings and JSON mapping are configured
     * through Javalin's public configuration API.
     *
     * <p>Example: {@code JavalinFeature.of((meteor, config) ->
     * config.routes.get("/health", ctx -> ctx.result("ok")))}.
     *
     * @param configuration application configuration
     * @param dependencies features that must be running before accepting HTTP requests
     * @return a new managed feature definition
     */
    public static StandaloneFeature of(
        Configuration configuration,
        NamespacedKey... dependencies
    ) {
        Objects.requireNonNull(configuration);
        return StandaloneFeature.of(ID, context -> new Session(context, configuration), dependencies);
    }

    private static final class Session implements StandaloneFeature.Session {
        private final StandaloneContext context;
        private final Configuration configuration;
        private Javalin application;
        private RegistrationHandle<Javalin> registration;
        private ExecutorService ownedExecutor;
        private CompletableFuture<Void> drain;

        private Session(StandaloneContext context, Configuration configuration) {
            this.context = context;
            this.configuration = configuration;
        }

        @Override
        public void start() {
            application = Javalin.create(config -> {
                config.jetty.host = "127.0.0.1";
                config.jetty.port = 8080;
                config.concurrency.useVirtualThreads = true;
                config.http.asyncTimeout = 30_000L;
                config.startup.showJavalinBanner = false;
                config.startup.showOldJavalinVersionWarning = false;
                config.startup.startupWatcherEnabled = false;
                config.jetty.modifyServer(server ->
                    server.setStopTimeout(Math.max(1L, context.settings().shutdownTimeout().toMillis()))
                );

                var defaultExecutor = config.concurrency.executor;
                configuration.configure(context, config);
                if (config.concurrency.executor == defaultExecutor) {
                    var name = context.platform().descriptor().identity().id() + "-http-async-";
                    if (config.concurrency.useVirtualThreads) {
                        ownedExecutor = Executors.newThreadPerTaskExecutor(
                            Thread.ofVirtual()
                                .name(name, 0)
                                .inheritInheritableThreadLocals(false)
                                .factory()
                        );
                    } else {
                        var limits = context.settings().io();
                        int queued = limits.maxOutstanding() - limits.parallelism();
                        ownedExecutor = new ThreadPoolExecutor(
                            limits.parallelism(),
                            limits.parallelism(),
                            0L,
                            TimeUnit.NANOSECONDS,
                            queued == 0 ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(queued),
                            Thread.ofPlatform()
                                .name(name, 0)
                                .daemon(true)
                                .inheritInheritableThreadLocals(false)
                                .factory(),
                            new ThreadPoolExecutor.AbortPolicy()
                        );
                    }
                    config.concurrency.executor = Util.createLazy(() -> new AsyncExecutor(ownedExecutor));
                }

                config.jetty.modifyServer(server -> {
                    if (!(server.getHandler() instanceof GracefulHandler)) {
                        server.insertHandler(new GracefulHandler());
                    }
                });
            });

            registration = context.services().register(Javalin.class, application);
            application.start();
        }

        @Override
        public void quiesce() throws Exception {
            Duration timeout = context.settings().shutdownTimeout();
            long started = System.nanoTime();

            if (application != null) {
                var server = application.jettyServer().server();
                if (server.isStarted()) {
                    if (drain == null) {
                        drain = Graceful.shutdown(server);
                    }
                    drain.get(remaining(timeout, started), TimeUnit.NANOSECONDS);
                }
            }

            if (ownedExecutor != null) {
                ownedExecutor.shutdown();
                if (!ownedExecutor.awaitTermination(remaining(timeout, started), TimeUnit.NANOSECONDS)) {
                    throw new TimeoutException("Javalin async tasks did not retire");
                }
            }

            if (application != null) {
                application.stop();
            }
        }

        private static long remaining(Duration timeout, long started) {
            return Math.max(0L, timeout.toNanos() - (System.nanoTime() - started));
        }

        @Override
        public void close() throws Exception {
            quiesce();
            if (registration != null) {
                registration.close();
                registration = null;
            }
            application = null;
            ownedExecutor = null;
            drain = null;
        }
    }
}
