package me.blueslime.meteor.minecraft.status.api;

import java.util.Objects;

/** Explicit configured TCP host and port. No automatic SRV lookup or arbitrary redirects. */
public record ServerEndpoint(
    String host,
    int port
) {
    public ServerEndpoint {
        Objects.requireNonNull(host);
        if (host.isBlank()
            || host.length() > 255
            || host.chars()
                .anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))
            || port < 1
            || port > 65535) {
            throw new IllegalArgumentException("Invalid Minecraft endpoint");
        }
    }
}
