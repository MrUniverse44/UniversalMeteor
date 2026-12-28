package me.blueslime.meteor.minecraft.network.probe.host;

import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import me.blueslime.meteor.minecraft.network.probe.*;
import me.blueslime.meteor.minecraft.status.client.StatusClient;
import me.blueslime.meteor.platforms.runtime.host.HostFeature;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/** Selected explicitly. Registration alone never scans arbitrary addresses. */
public final class ProbeHostFeature {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:network-probes");

    private ProbeHostFeature() {}

    public static HostFeature feature(
        int protocol,
        int capacity,
        Duration timeout,
        Optional<ProbeLoop.Policy> policy,
        NamespacedKey... dependencies
    ) {
        Objects.requireNonNull(timeout);
        Objects.requireNonNull(policy);
        if (capacity < 1 || timeout.toMillis() < 1 || timeout.toMillis() > 30000) {
            throw new IllegalArgumentException("Invalid probe settings");
        }
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                StatusClient client;
                NetworkProbe probe;
                ProbeLoop loop;
                RegistrationHandle<NetworkProbe> probeRegistration;
                RegistrationHandle<ProbeLoop> loopRegistration;

                public void start() {
                    var directory = ctx.services().require(BackendDirectory.Mutable.class);
                    client = new StatusClient(ctx.io(), ID, timeout);
                    probe = new NetworkProbe(client, directory, protocol, capacity);
                    probeRegistration = ctx.services().register(NetworkProbe.class, probe);
                    if (policy.isPresent()) {
                        loop = new ProbeLoop(
                            probe,
                            directory,
                            ctx.timers(),
                            ID.child("loop"),
                            policy.orElseThrow()
                        );
                        loopRegistration = ctx.services().register(ProbeLoop.class, loop);
                    }
                }

                public void quiesce() throws Exception {
                    if (loop != null) {
                        loop.close();
                    }
                    if (probe != null) {
                        probe.close();
                    }
                    if (client != null) {
                        client.close();
                    }
                    if (probe != null
                        && !probe.awaitIdle(ctx.options().drainTimeout())) {
                        throw new IllegalStateException("Network probes still active");
                    }
                }

                public void close() throws Exception {
                    quiesce();
                    if (loopRegistration != null) {
                        loopRegistration.close();
                    }
                    if (probeRegistration != null) {
                        probeRegistration.close();
                    }
                }
            },
            dependencies
        );
    }
}
