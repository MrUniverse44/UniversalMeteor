package me.blueslime.meteor.minecraft.skins.api;

import java.util.*;

public sealed interface SkinRequest
    permits SkinRequest.PlayerId, SkinRequest.PlayerName, SkinRequest.Texture {
    record PlayerId(
        UUID id
    ) implements SkinRequest {
        public PlayerId {
            Objects.requireNonNull(id);
        }
    }

    record PlayerName(
        String name
    ) implements SkinRequest {
        public PlayerName {
            if (!Objects.requireNonNull(name).matches("[A-Za-z0-9_]{1,16}")) {
                throw new IllegalArgumentException("Invalid username");
            }
            name = name.toLowerCase(Locale.ROOT);
        }
    }

    record Texture(
        SkinTexture value
    ) implements SkinRequest {
        public Texture {
            Objects.requireNonNull(value);
        }
    }
}
