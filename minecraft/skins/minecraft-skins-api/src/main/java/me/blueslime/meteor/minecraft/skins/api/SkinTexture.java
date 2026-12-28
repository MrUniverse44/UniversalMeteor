package me.blueslime.meteor.minecraft.skins.api;

import java.net.URI;
import java.util.*;

/** Canonical Mojang texture URL, optionally carrying the original signed property. */
public record SkinTexture(
    URI url,
    Optional<Property> property
) {
    public record Property(
        String value,
        Optional<String> signature
    ) {
        public Property {
            if (Objects.requireNonNull(value).isBlank() || value.length() > 8192) {
                throw new IllegalArgumentException("Invalid property");
            }
            signature = Objects.requireNonNull(signature);
            signature.ifPresent(
                s -> {
                    if (s.isBlank() || s.length() > 8192) {
                        throw new IllegalArgumentException("Invalid signature");
                    }
                }
            );
        }
    }

    public SkinTexture {
        Objects.requireNonNull(url);
        Objects.requireNonNull(property);
        if (!("http".equalsIgnoreCase(url.getScheme()) || "https".equalsIgnoreCase(url.getScheme()))
            || !"textures.minecraft.net".equalsIgnoreCase(url.getHost())
            || url.getUserInfo() != null
            || url.getPort() != -1
            || url.getQuery() != null
            || url.getFragment() != null
            || (url.getPath() == null
                || !url.getPath().matches("/texture/[0-9a-fA-F]{32,128}"))) {
            throw new IllegalArgumentException("Invalid Mojang texture URL");
        }
        url = URI.create("https://textures.minecraft.net" + url.getPath().toLowerCase(Locale.ROOT));
    }

    public static SkinTexture ofHash(String hash) {
        return new SkinTexture(
            URI.create("https://textures.minecraft.net/texture/" + hash),
            Optional.empty()
        );
    }
}
