package me.blueslime.meteor.platforms.api;

import java.util.Locale;

public enum PlatformType {
    STANDALONE,
    BUKKIT,
    SPIGOT,
    PAPER,
    FOLIA,
    VELOCITY,
    BUNGEECORD,
    SPONGE,
    FABRIC,
    FORGE,
    NEOFORGE,
    HYTALE_BACKEND,
    HYTALE_PROXY,
    OTHER;

    public String id() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
