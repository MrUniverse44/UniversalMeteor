package me.blueslime.meteor.minecraft.network.presence.valkey;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.network.messaging.PresenceEpochAuthority;
import me.blueslime.meteor.valkey.client.ValkeyClient;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Atomic, non-expiring per-node counter in an operator-managed authoritative Valkey deployment. */
public final class ValkeyPresenceEpochAuthority implements PresenceEpochAuthority {
    private final ValkeyClient client;
    private final String prefix;

    public ValkeyPresenceEpochAuthority(ValkeyClient client, String namespace) {
        this.client = Objects.requireNonNull(client);
        if (!Objects.requireNonNull(namespace).matches("[A-Za-z0-9_.:-]{1,100}")) {
            throw new IllegalArgumentException("Invalid presence namespace");
        }
        prefix = namespace + ":meteor:presence-epoch:v1:";
    }

    @Override
    public long acquire(NamespacedKey node) {
        long epoch = client.execute(j -> j.incr(key(node)));
        if (epoch < 1) {
            throw new IllegalStateException(
                "Presence epoch authority returned a non-positive value"
            );
        }
        return epoch;
    }

    @Override
    public boolean current(NamespacedKey node, long epoch) {
        if (epoch < 1) {
            return false;
        }
        return Long.toString(epoch).equals(client.execute(j -> j.get(key(node))));
    }

    public String key(NamespacedKey node) {
        try {
            return prefix
                + HexFormat.of()
                    .formatHex(
                        MessageDigest.getInstance("SHA-256")
                            .digest(
                                Objects.requireNonNull(node)
                                    .toString()
                                    .getBytes(StandardCharsets.UTF_8)
                            )
                    );
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
