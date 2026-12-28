package me.blueslime.meteor.bukkit.actions;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.status.api.ServerEndpoint;
import me.blueslime.meteor.minecraft.transfer.api.TransferRequest;
import java.util.*;

/**
 * Explicit native endpoint or backend identifier. Never interpret an ambiguous host:id as a port.
 */
public final class TransferTargets {
    private TransferTargets() {}

    public static TransferRequest.Target backend(String id) {
        return new TransferRequest.Backend(new ServerId(NamespacedKey.parse(id)));
    }

    public static TransferRequest.Direct direct(String host, String port) {
        Objects.requireNonNull(host);
        if (!host.matches("[A-Za-z0-9][A-Za-z0-9.-]{0,252}")
            && !host.matches("[0-9a-fA-F:]{2,45}")) {
            throw new IllegalArgumentException("Invalid configured host");
        }
        if (host.contains("..") || !port.matches("[0-9]{1,5}")) {
            throw new IllegalArgumentException("Invalid configured endpoint");
        }
        return new TransferRequest.Direct(new ServerEndpoint(host, Integer.parseInt(port)));
    }
}
