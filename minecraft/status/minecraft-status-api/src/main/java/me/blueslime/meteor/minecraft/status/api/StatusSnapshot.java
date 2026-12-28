package me.blueslime.meteor.minecraft.status.api;

import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.text.api.Text;
import java.util.*;

/** Explicit displayed status. Counts need not equal actual connected players. */
public record StatusSnapshot(
    Text description,
    Version version,
    Optional<Players> players,
    Optional<Icon> icon,
    StatusFields fields
) {
    public StatusSnapshot(
        Text description,
        Version version,
        Optional<Players> players,
        Optional<Icon> icon
    ) {
        this(description, version, players, icon, StatusFields.DEFAULT);
    }

    /** Use explicit preserve or remove policies for absent optional values. */
    public StatusSnapshot withFields(StatusFields fields) {
        return new StatusSnapshot(description, version, players, icon, fields);
    }

    public record Version(
        String name,
        int protocol
    ) {
        public Version {
            if (Objects.requireNonNull(name).length() > 256) {
                throw new IllegalArgumentException("Version name too long");
            }
        }
    }

    public record Sample(
        PlayerId id,
        String name
    ) {
        public Sample {
            Objects.requireNonNull(id);
            if (Objects.requireNonNull(name).length() > 256) {
                throw new IllegalArgumentException("Sample name too long");
            }
        }
    }

    public record Players(
        int online,
        int max,
        List<Sample> sample
    ) {
        public Players {
            if (online < 0 || max < 0) {
                throw new IllegalArgumentException("Negative player counts");
            }
            sample = List.copyOf(sample);
            if (sample.size() > 256) {
                throw new IllegalArgumentException("Sample limit");
            }
        }
    }

    /**
     * Immutable data URI. Platform adapters validate PNG and prepare the native icon outside ping.
     */
    public record Icon(
        String dataUri
    ) {
        public Icon {
            if (!Objects.requireNonNull(dataUri).startsWith("data:image/png;base64,")
                || dataUri.length() > 350000) {
                throw new IllegalArgumentException("Invalid favicon");
            }
            byte[] png = Base64.getDecoder()
                .decode(dataUri.substring("data:image/png;base64,".length()));
            if (png.length < 33
                || png.length > 262144
                || !Arrays.equals(
                    Arrays.copyOf(png, 8),
                    new byte[] { (byte) 137, 80, 78, 71, 13, 10, 26, 10 }
                )
                || java.nio.ByteBuffer.wrap(png, 8, 16).getInt() != 13
                || java.nio.ByteBuffer.wrap(png, 12, 4).getInt() != 0x49484452
                || java.nio.ByteBuffer.wrap(png, 16, 8).getInt() != 64
                || java.nio.ByteBuffer.wrap(png, 20, 4).getInt() != 64) {
                throw new IllegalArgumentException("Expected 64x64 PNG");
            }
        }
    }

    public StatusSnapshot {
        Objects.requireNonNull(description);
        Objects.requireNonNull(version);
        Objects.requireNonNull(players);
        Objects.requireNonNull(icon);
        Objects.requireNonNull(fields);
        if (players.isPresent() && fields.players() != StatusFields.OptionalField.DEFAULT
            || icon.isPresent() && fields.icon() != StatusFields.OptionalField.DEFAULT) {
            throw new IllegalArgumentException("Preserve/remove cannot also supply a replacement");
        }
    }
}
