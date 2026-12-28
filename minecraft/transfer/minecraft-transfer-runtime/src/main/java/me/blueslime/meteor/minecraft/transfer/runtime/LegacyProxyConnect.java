package me.blueslime.meteor.minecraft.transfer.runtime;

import java.io.*;
import java.util.Objects;

/**
 * The standard BungeeCord plugin-message Connect payload. The result means request sent, never
 * confirmed migration.
 */
public final class LegacyProxyConnect {
    public static final String CHANNEL = "BungeeCord";

    private LegacyProxyConnect() {}

    public static byte[] payload(String exactBackendName) {
        Objects.requireNonNull(exactBackendName);
        if (exactBackendName.isBlank()
            || exactBackendName.length() > 256
            || exactBackendName.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid proxy backend name");
        }
        try (var buffer = new ByteArrayOutputStream(8 + exactBackendName.length() * 3);
            var output = new DataOutputStream(buffer)) {
            output.writeUTF("Connect");
            output.writeUTF(exactBackendName);
            return buffer.toByteArray();
        } catch (IOException impossible) {
            throw new UncheckedIOException(impossible);
        }
    }
}
