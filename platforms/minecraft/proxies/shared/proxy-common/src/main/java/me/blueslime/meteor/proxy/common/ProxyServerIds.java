package me.blueslime.meteor.proxy.common;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.ServerId;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

/** Deterministic, case-preserving conversion of native server names to legal neutral IDs. */
public final class ProxyServerIds {
    private ProxyServerIds() {}

    public static ServerId fromNative(String name) {
        if (name == null || name.isBlank() || name.length() > 256) {
            throw new IllegalArgumentException("Native backend name");
        }
        return new ServerId(
            NamespacedKey.of(
                "proxy",
                "native/"
                    + HexFormat.of().formatHex(name.getBytes(StandardCharsets.UTF_8))
            )
        );
    }
}
