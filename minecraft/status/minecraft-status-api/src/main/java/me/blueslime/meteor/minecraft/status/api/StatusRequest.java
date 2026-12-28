package me.blueslime.meteor.minecraft.status.api;

import java.util.*;

/** No remote IP or player identity. Unknown protocol/locale are explicit. */
public record StatusRequest(
    String host,
    OptionalInt protocol,
    Optional<Locale> locale
) {
    public StatusRequest {
        host = normalize(host);
        Objects.requireNonNull(protocol);
        Objects.requireNonNull(locale);
    }

    public static String normalize(String host) {
        if (host == null) {
            return "";
        }
        if (host.length() > 255 || host.indexOf('\0') >= 0) {
            return "";
        }
        return host.strip().toLowerCase(Locale.ROOT);
    }

    /** Bukkit may supply host:port. Strip only a well-formed port, preserving raw IPv6. */
    public static String handshakeHost(String host) {
        String h = normalize(host);
        if (h.startsWith("[") && h.contains("]")) {
            int end = h.indexOf(']');
            if (h.length() == end + 1 || h.substring(end + 1).matches(":[0-9]{1,5}")) {
                return h.substring(1, end);
            }
        }
        int colon = h.indexOf(':');
        if (colon > 0
            && colon == h.lastIndexOf(':')
            && h.substring(colon + 1).matches("[0-9]{1,5}")) {
            return h.substring(0, colon);
        }
        return h;
    }

    public static StatusRequest unknown() {
        return new StatusRequest("", OptionalInt.empty(), Optional.empty());
    }
}
