import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.events.PlatformLifecycleEvent;
import me.blueslime.meteor.platforms.runtime.PlatformRuntime;
import me.blueslime.meteor.platforms.scheduler.*;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;

/** Executable neutral example, not an actual Minecraft or standalone adapter. */
public final class PlatformExample {
    public static void main(String[] args) throws Exception {
        var owner = NamespacedKey.parse("demo:module");
        var feature = CapabilityKey.of("demo:feature", String.class);
        try (var executor = TaskExecutor.io("platform-example", TaskLimits.of(4, 16))) {
            var scheduler = new ManagedPlatformScheduler(
                new CoreAsyncDispatch(executor, owner),
                SchedulerLimits.of(16, 8)
            );
            var descriptor = new PlatformDescriptor(
                MeteorIdentity.of("demo:host", "4.0.0"),
                PlatformType.STANDALONE,
                "example",
                "1"
            );
            var lifecycle = new ArrayList<PlatformState>();
            try (var runtime = PlatformRuntime.builder(descriptor, scheduler)
                .capabilities(
                    PlatformCapabilities.builder()
                        .add(feature, "available")
                        .build()
                )
                .add(
                    owner,
                    (services, context) -> context.own(
                        services.services()
                            .register(Integer.class, 42)
                    )
                )
                .build()) {
                runtime.events()
                    .subscribe(
                        PlatformLifecycleEvent.class,
                        owner,
                        event -> lifecycle.add(event.current())
                    );
                runtime.start();
                if (!"available".equals(runtime.capability(feature).orElseThrow())) {
                    throw new AssertionError("capability");
                }
                if (runtime.services().require(Integer.class) != 42) {
                    throw new AssertionError("service");
                }
                try (var scope = runtime.scheduler().openScope(owner)) {
                    var task = scope.submit(
                        ExecutionTarget.async(),
                        cancel -> Thread.currentThread().isVirtual()
                    );
                    if (!task.result().toCompletableFuture().get(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("virtual worker");
                    }
                    if (scheduler.supports(ExecutionTarget.global(), ScheduleDelay.immediate())) {
                        throw new AssertionError("unsafe fallback");
                    }
                }
            }
            if (!lifecycle.equals(
                List.of(
                    PlatformState.STARTING,
                    PlatformState.RUNNING,
                    PlatformState.STOPPING,
                    PlatformState.STOPPED
                )
            )) {
                throw new AssertionError(lifecycle);
            }
        }
        System.out.println(
            "Platform example: capabilities, scoped virtual work, lifecycle and safe unsupported targets OK"
        );
    }
}
