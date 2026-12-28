package me.blueslime.meteor.hytale.proxy;

import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import ru.hytalemodding.lineage.api.mod.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BooleanSupplier;

/** Explicitly allowed transfer/message operations delegated to the real third-party API. */
public final class LineageNetwork implements HostFeature.Session {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:lineage-network");
    private final ModContext mod;
    private final HostContext context;
    private final LineagePresence presence;
    private final BooleanSupplier allowedCaller;
    private final Set<String> allowlistedBackends;
    private final ReentrantReadWriteLock gate = new ReentrantReadWriteLock();
    private RegistrationHandle<LineageNetwork> registration;
    private volatile boolean active;

    LineageNetwork(
        ModContext mod,
        HostContext context,
        BooleanSupplier allowedCaller,
        Set<String> allowlistedBackends
    ) {
        this.mod = mod;
        this.context = context;
        this.allowedCaller = Objects.requireNonNull(allowedCaller);
        this.allowlistedBackends = Set.copyOf(allowlistedBackends);
        presence = context.services().find(LineagePresence.class).orElseThrow();
    }

    public static HostFeature feature(
        ModContext mod,
        BooleanSupplier caller,
        Set<String> allowlistedBackends
    ) {
        return HostFeature.of(
            ID,
            ctx -> new LineageNetwork(mod, ctx, caller, allowlistedBackends),
            LineagePresence.ID
        );
    }

    @Override
    public void start() {
        registration = context.services().register(LineageNetwork.class, this);
        active = true;
    }

    /** True means native transfer accepted. Not proof of a remote connection. */
    public boolean transfer(UUID player, UUID session, String backend) {
        Objects.requireNonNull(backend);
        gate.readLock().lock();
        try {
            check(ModCapability.ROUTING);
            if (!allowlistedBackends.contains(backend) || mod.getBackends().get(backend) == null) {
                throw new SecurityException("Backend not allowlisted/configured");
            }
            var current = presence.current(player, session);
            if (current.isEmpty()) {
                return false;
            }
            current.get().transferTo(backend);
            return true;
        } finally {
            gate.readLock().unlock();
        }
    }

    public boolean message(UUID player, UUID session, String message) {
        Objects.requireNonNull(message);
        if (message.length() > 4096) {
            throw new IllegalArgumentException("Message too long");
        }
        gate.readLock().lock();
        try {
            check(ModCapability.MESSAGING);
            var current = presence.current(player, session);
            if (current.isEmpty()) {
                return false;
            }
            current.get().sendMessage(message);
            return true;
        } finally {
            gate.readLock().unlock();
        }
    }

    private void check(ModCapability capability) {
        if (!active || !allowedCaller.getAsBoolean()) {
            throw new IllegalStateException("Lineage native operation unavailable on this caller");
        }
        if (!mod.getCapabilities().contains(capability)) {
            throw new SecurityException("Lineage grant required: " + capability);
        }
    }

    @Override
    public void quiesce() {
        active = false;
        try {
            if (!gate.writeLock()
                .tryLock(context.options().drainTimeout().toNanos(), TimeUnit.NANOSECONDS)) {
                throw new IllegalStateException("Lineage network operations still active");
            }
            gate.writeLock().unlock();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted Lineage retirement", ex);
        }
    }

    @Override
    public void close() {
        quiesce();
        if (registration != null) {
            registration.close();
        }
    }
}
