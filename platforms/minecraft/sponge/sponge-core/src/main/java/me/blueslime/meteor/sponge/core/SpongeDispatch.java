package me.blueslime.meteor.sponge.core;

import me.blueslime.meteor.platforms.api.scheduler.*;
import org.spongepowered.api.Server;
import org.spongepowered.api.scheduler.Task;
import org.spongepowered.api.util.Ticks;
import org.spongepowered.plugin.PluginContainer;
import java.util.Objects;
import java.util.function.Consumer;

/** Native global scheduler. No claim of region/entity affinity, nor tick-to-wall conversion. */
public final class SpongeDispatch implements SchedulerDispatch {
    interface Port {
        boolean onMainThread();

        Ticket submit(long delayTicks, Runnable task);
    }

    private final Port port;

    public SpongeDispatch(Server server, PluginContainer plugin) {
        Objects.requireNonNull(server);
        Objects.requireNonNull(plugin);
        port = new Port() {
            public boolean onMainThread() {
                return server.onMainThread();
            }

            public Ticket submit(long delayTicks, Runnable run) {
                var builder = Task.builder().plugin(plugin).execute(run);
                if (delayTicks != 0) {
                    builder.delay(Ticks.of(delayTicks));
                }
                var task = server.scheduler().submit(builder.build());
                return task::cancel;
            }
        };
    }

    SpongeDispatch(Port port) {
        this.port = Objects.requireNonNull(port);
    }

    @Override
    public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
        return target instanceof ExecutionTarget.Global
            && (delay instanceof ScheduleDelay.Ticks || delay.isZero());
    }

    @Override
    public boolean isOn(ExecutionTarget target) {
        return target instanceof ExecutionTarget.Global && port.onMainThread();
    }

    @Override
    public Ticket dispatch(
        ExecutionTarget target,
        ScheduleDelay delay,
        Runnable run,
        Consumer<Throwable> reject
    ) {
        if (!supports(target, delay)) {
            throw new UnsupportedOperationException("Sponge global tick lane only");
        }
        long ticks = delay instanceof ScheduleDelay.Ticks t ? t.value() : 0;
        return port.submit(
            ticks,
            () -> {
                if (!port.onMainThread()) {
                    reject.accept(
                        new IllegalStateException(
                            "Sponge scheduler callback not on server thread"
                        )
                    );
                    return;
                }
                run.run();
            }
        );
    }
}
