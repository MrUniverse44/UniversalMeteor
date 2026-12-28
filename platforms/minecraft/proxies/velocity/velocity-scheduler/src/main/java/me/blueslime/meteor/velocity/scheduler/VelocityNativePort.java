package me.blueslime.meteor.velocity.scheduler;

import com.velocitypowered.api.proxy.ProxyServer;
import me.blueslime.meteor.platforms.api.scheduler.SchedulerDispatch;
import java.time.Duration;
import java.util.Objects;

public final class VelocityNativePort implements VelocityDispatchPort {
    private final ProxyServer proxy;
    private final Object plugin;

    public VelocityNativePort(ProxyServer proxy, Object plugin) {
        this.proxy = Objects.requireNonNull(proxy);
        this.plugin = Objects.requireNonNull(plugin);
    }

    public SchedulerDispatch.Ticket enqueue(Duration delay, Runnable work) {
        var builder = proxy.getScheduler().buildTask(plugin, work);
        if (!delay.isZero()) {
            builder.delay(delay);
        }
        return builder.schedule()::cancel;
    }
}
