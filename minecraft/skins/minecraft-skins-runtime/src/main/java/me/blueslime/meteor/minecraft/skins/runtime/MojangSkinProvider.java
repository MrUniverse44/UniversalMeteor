package me.blueslime.meteor.minecraft.skins.runtime;

import me.blueslime.meteor.minecraft.skins.codec.SkinPropertyCodec;

import me.blueslime.meteor.minecraft.skins.api.*;
import me.blueslime.meteor.serialization.api.DataValue.*;
import me.blueslime.meteor.serialization.json.JsonFormat;
import java.net.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.time.Duration;
import java.util.*;

/**
 * Opt-in official Mojang profile lookup. No native object access, arbitrary URLs, redirects or
 * unlimited response body.
 */
public final class MojangSkinProvider implements SkinProvider {
    private final int timeout;

    public MojangSkinProvider(Duration timeout) {
        if (timeout.isZero()
            || timeout.isNegative()
            || timeout.compareTo(Duration.ofSeconds(15)) > 0
            || timeout.toMillis() < 1) {
            throw new IllegalArgumentException("Timeout 1ms-15s");
        }
        this.timeout = Math.toIntExact(timeout.toMillis());
    }

    @Override
    public Optional<SkinTexture> find(SkinRequest request) throws Exception {
        if (request instanceof SkinRequest.Texture t) {
            return Optional.of(t.value());
        }
        String id;
        if (request instanceof SkinRequest.PlayerId p) {
            id = p.id().toString().replace("-", "");
        } else {
            var name = ((SkinRequest.PlayerName) request).name();
            var response = get(URI.create("https://api.mojang.com/users/profiles/minecraft/" + name));
            if (response.isEmpty()) {
                return Optional.empty();
            }
            id = identifier(response.get());
        }
        var response = get(
            URI.create(
                "https://sessionserver.mojang.com/session/minecraft/profile/"
                    + id
                    + "?unsigned=false"
            )
        );
        if (response.isEmpty()) {
            return Optional.empty();
        }
        return parseTexture(response.get(), id);
    }

    private static String identifier(ObjectValue doc) {
        String id = ((StringValue) doc.values().get("id")).value();
        if (!id.matches("[0-9a-fA-F]{32}")) {
            throw new IllegalArgumentException("Invalid Mojang profile ID");
        }
        return id.toLowerCase(Locale.ROOT);
    }

    static Optional<SkinTexture> parseTexture(ObjectValue profile, String expected) {
        if (!identifier(profile).equals(expected)) {
            throw new IllegalArgumentException("Mojang profile mismatch");
        }
        var values = (ArrayValue) profile.values().get("properties");
        SkinTexture found = null;
        for (var value : values.values()) {
            var obj = (ObjectValue) value;
            if (!"textures".equals(((StringValue) obj.values().get("name")).value())) {
                continue;
            }
            if (found != null) {
                throw new IllegalArgumentException("Duplicate texture property");
            }
            String property = ((StringValue) obj.values().get("value")).value();
            var raw = obj.values().get("signature");
            Optional<String> signature = raw instanceof StringValue s ? Optional.of(s.value()) : Optional.empty();
            found = SkinPropertyCodec.decode(new SkinTexture.Property(property, signature));
        }
        return Optional.ofNullable(found);
    }

    private Optional<ObjectValue> get(URI uri) throws IOException {
        var conn = (HttpURLConnection) uri.toURL().openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(timeout);
        conn.setReadTimeout(timeout);
        conn.setRequestProperty("Accept", "application/json");
        try {
            int status = conn.getResponseCode();
            if (status == 204 || status == 404) {
                return Optional.empty();
            }
            if (status != 200) {
                throw new IOException("Mojang profile HTTP status " + status);
            }
            try (var in = conn.getInputStream()) {
                byte[] bytes = in.readNBytes(32769);
                if (bytes.length > 32768) {
                    throw new IOException("Mojang response too large");
                }
                String json = StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
                return Optional.of((ObjectValue) new JsonFormat().decode(json));
            }
        } finally {
            conn.disconnect();
        }
    }
}
