package me.blueslime.meteor.hytale.proxy;

import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import ru.hytalemodding.lineage.api.mod.LineageMod;
import ru.hytalemodding.lineage.api.command.CommandSender;
import ru.hytalemodding.lineage.api.player.ProxyPlayer;
import java.util.*;

/**
 * Actual Lineage lifecycle entry base for an operator-authored, annotated mod. Source-only: the
 * third-party API is AGPL, and no proxy distribution or Hytale protocol compatibility is asserted.
 */
public abstract class MeteorLineageMod extends LineageMod {
    private final ThreadLocal<Boolean> lifecycle = new ThreadLocal<>();
    private volatile PlatformHost host;

    protected abstract String verifiedProxyRuntimeVersion();

    protected abstract boolean nativeCaller();

    protected Set<String> allowedBackends() {
        return Set.of();
    }

    /**
     * Supply only if the embedding proxy provides the authoritative native command session mapping.
     */
    protected Optional<ProxyPlayer> exactPlayer(CommandSender sender) {
        return sender instanceof ProxyPlayer player ? Optional.of(player) : Optional.empty();
    }

    @Override
    public final void onEnable() {
        lifecycle.set(true);
        try {
            host = LineageCore.builder(
                getContext(),
                verifiedProxyRuntimeVersion(),
                MeteorIdentity.of("meteor:lineage", "4.0.0"),
                () -> Boolean.TRUE.equals(lifecycle.get()),
                this::nativeCaller,
                SchedulerLimits.of(256, 64),
                allowedBackends(),
                this::exactPlayer
            )
                .build();
            host.start();
        } finally {
            lifecycle.remove();
        }
    }

    @Override
    public final void onDisable() {
        lifecycle.set(true);
        try {
            var current = host;
            if (current != null) {
                current.close();
            }
        } finally {
            lifecycle.remove();
        }
    }

    public final PlatformHost host() {
        var value = host;
        if (value == null) {
            throw new IllegalStateException("Lineage Meteor host not initialized");
        }
        return value;
    }
}
