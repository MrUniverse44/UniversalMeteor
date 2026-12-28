package example;

import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.concurrency.TaskResult;
import me.blueslime.meteor.standalone.javalin.JavalinHost;

import java.nio.file.Path;
import java.util.Map;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Path data = Path.of(args.length > 1 ? args[1] : "data");

        var host = JavalinHost.builder(MeteorIdentity.of("example:backend", "1.0.0"), data)
            .bind("127.0.0.1", port)
            .configure((meteor, config) -> {
                config.events.serverStopped(() -> System.out.println("HTTP stopped"));
                config.routes.get("/health", ctx -> ctx.json(Map.of("status", "ok")));
                config.routes.get("/async", ctx -> ctx.future(() -> meteor.io()
                    .submit(token -> Map.of("status", "async-ok"))
                    .result()
                    .thenApply(TaskResult::orThrow)
                    .thenAccept(ctx::json)
                    .toCompletableFuture()
                ));
            })
            .build()
            .startWithShutdownHook();

        System.out.println("HTTP port: " + host.application().port());
    }
}
