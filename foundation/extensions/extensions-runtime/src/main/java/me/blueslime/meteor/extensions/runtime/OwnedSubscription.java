package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.events.Subscription;
import java.util.Objects;

/** Keep scalar identity after closure. Never retain a raw registration's module event type. */
final class OwnedSubscription implements Subscription {
    private final long id;
    private final NamespacedKey owner;
    private Subscription delegate;

    OwnedSubscription(Subscription delegate) {
        this.delegate = Objects.requireNonNull(delegate);
        this.id = delegate.id();
        this.owner = delegate.owner();
    }

    @Override
    public long id() {
        return id;
    }

    @Override
    public NamespacedKey owner() {
        return owner;
    }

    @Override
    public synchronized boolean isActive() {
        if (delegate != null && !delegate.isActive()) {
            delegate = null;
        }
        return delegate != null;
    }

    @Override
    public synchronized void close() {
        if (delegate == null) {
            return;
        }
        delegate.close();
        delegate = null;
    }
}
