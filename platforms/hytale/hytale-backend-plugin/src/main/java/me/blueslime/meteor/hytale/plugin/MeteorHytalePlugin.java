package me.blueslime.meteor.hytale.plugin;

import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.plugin.JavaPluginInit;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.logging.*;
import me.blueslime.meteor.hytale.core.HytaleCore;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import java.time.Duration;
import java.io.IOException;
import java.util.logging.Level;

/** Real official plugin entry point. The backend module remains a separately consumable library. */
public final class MeteorHytalePlugin extends JavaPlugin {
    private final ThreadLocal<Boolean> lifecycle = new ThreadLocal<>();
    private volatile PlatformHost host;

    public MeteorHytalePlugin(JavaPluginInit init) {
        super(init);
    }

    @Override
    protected void setup() {
        lifecycle.set(true);
        try {
            var identity = MeteorIdentity.of("meteor:hytale-backend", "4.0.0");
            var nativeLogger = getLogger();
            var logger = new MeteorLogger(
                identity.id(),
                new LogSink() {
                    public boolean isEnabled(LogLevel severity) {
                        return nativeLogger.at(level(severity)).isEnabled();
                    }

                    public void write(LogEntry event) {
                        var log = nativeLogger.at(level(event.level()));
                        if (event.cause() != null) {
                            log = log.withCause(event.cause());
                        }
                        log.log(
                            "%s",
                            event.owner()
                                + " "
                                + event.context()
                                + " "
                                + event.message()
                        );
                    }
                }
            );
            // No referrals are enabled unless the operator explicitly lists a destination.
            var allowed = ReferralAllowlist.read(getDataDirectory());
            host = HytaleCore.fullBuilder(
                this,
                identity,
                logger,
                () -> Boolean.TRUE.equals(lifecycle.get()),
                SchedulerLimits.of(256, 64),
                Duration.ofSeconds(5),
                allowed
            )
                .build();
            host.start();
        } catch (IOException invalid) {
            throw new IllegalStateException("Cannot read Hytale referral allowlist", invalid);
        } finally {
            lifecycle.remove();
        }
    }

    @Override
    protected void start() {
        getLogger().atInfo().log("UniversalMeteor Hytale backend running");
    }

    @Override
    protected void shutdown() {
        lifecycle.set(true);
        try {
            var value = host;
            if (value != null) {
                try {
                    value.close();
                } catch (RuntimeException blocked) {
                    getLogger()
                        .atSevere()
                        .withCause(blocked)
                        .log(
                            "Meteor shutdown blocked; restart server rather than forcing classloader closure"
                        );
                }
            }
        } finally {
            lifecycle.remove();
        }
    }

    public PlatformHost host() {
        var value = host;
        if (value == null) {
            throw new IllegalStateException("Hytale host not initialized");
        }
        return value;
    }

    private static Level level(LogLevel severity) {
        return switch (severity) {
        case TRACE -> Level.FINEST;
        case DEBUG -> Level.FINE;
        case INFO -> Level.INFO;
        case WARN -> Level.WARNING;
        case ERROR -> Level.SEVERE;
        };
    }
}
