package me.blueslime.meteor.valkey.client;

import io.valkey.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;

/**
 * Bounded single-node Valkey pool and optional Core virtual-thread execution. No connection escapes
 * a borrowed callback.
 */
public final class ValkeyClient implements AutoCloseable {
    public record Config(
        String host,
        int port,
        String user,
        String password,
        int database,
        boolean tls,
        int maxConnections,
        Duration timeout
    ) {
        public Config {
            if (Objects.requireNonNull(host).isBlank()
                || port < 1
                || port > 65535
                || database < 0
                || maxConnections < 1
                || maxConnections > 256
                || timeout == null
                || timeout.toMillis() < 1
                || timeout.toMillis() > 120000) {
                throw new IllegalArgumentException("Invalid Valkey configuration");
            }
        }

        @Override
        public String toString() {
            return "ValkeyConfig[host="
                + host
                + ", port="
                + port
                + ", db="
                + database
                + ", tls="
                + tls
                + ", connections="
                + maxConnections
                + "]";
        }
    }

    private final JedisPool pool;
    private final TaskExecutor executor;
    private final TaskScope scope;
    private final boolean ownedExecutor;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);
    private volatile boolean closing;
    private boolean closed;

    private ValkeyClient(Config config, TaskExecutor executor, NamespacedKey owner, boolean owned) {
        this.executor = Objects.requireNonNull(executor);
        ownedExecutor = owned;
        var pc = new JedisPoolConfig();
        pc.setMaxTotal(config.maxConnections());
        pc.setMaxIdle(config.maxConnections());
        pc.setMinIdle(0);
        pc.setMaxWait(config.timeout());
        pc.setBlockWhenExhausted(true);
        var bc = DefaultJedisClientConfig.builder()
            .connectionTimeoutMillis((int) config.timeout().toMillis())
            .socketTimeoutMillis((int) config.timeout().toMillis())
            .database(config.database())
            .ssl(config.tls());
        if (config.user() != null) {
            bc.user(config.user());
        }
        if (config.password() != null) {
            bc.password(config.password());
        }
        pool = new JedisPool(pc, new HostAndPort(config.host(), config.port()), bc.build());
        try {
            scope = executor.openScope(owner);
        } catch (RuntimeException ex) {
            pool.close();
            throw ex;
        }
    }

    public static ValkeyClient connect(Config config, TaskExecutor executor, NamespacedKey owner) {
        return new ValkeyClient(config, executor, owner, false);
    }

    public static ValkeyClient connect(Config config) {
        var io = TaskExecutor.io(
            "valkey-client",
            TaskLimits.of(
                config.maxConnections(),
                Math.max(config.maxConnections(), config.maxConnections() * 4)
            )
        );
        try {
            return new ValkeyClient(config, io, NamespacedKey.parse("meteor:valkey-client"), true);
        } catch (RuntimeException ex) {
            io.close();
            throw ex;
        }
    }

    /** Advanced trusted driver access. Return detached values. Do not retain the supplied Jedis. */
    public <T> T execute(Function<Jedis, T> command) {
        lock.readLock().lock();
        try {
            if (closing || closed) {
                throw new IllegalStateException("Valkey client closed");
            }
            try (var connection = pool.getResource()) {
                return command.apply(connection);
            }
        } finally {
            lock.readLock().unlock();
        }
    }

    public <T> TaskHandle<T> async(Function<Jedis, T> command) {
        return scope.submit(
            token -> {
                token.throwIfCancellationRequested();
                return execute(command);
            }
        );
    }

    public String ping() {
        return execute(Jedis::ping);
    }

    @Override
    public void close() {
        // First seal async admission and physically drain. Direct calls use the lifecycle lock.
        if (lock.getReadHoldCount() > 0) {
            throw new IllegalStateException("Cannot close from a borrowed Valkey callback");
        }
        closing = true;
        scope.close();
        lock.writeLock().lock();
        try {
            if (!closed) {
                pool.close();
                closed = true;
            }
        } finally {
            lock.writeLock().unlock();
        }
        if (ownedExecutor) {
            executor.close();
        }
    }
}
