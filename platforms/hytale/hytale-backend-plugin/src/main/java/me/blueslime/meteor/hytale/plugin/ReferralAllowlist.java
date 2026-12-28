package me.blueslime.meteor.hytale.plugin;

import me.blueslime.meteor.hytale.core.HytaleWorldAccess.Endpoint;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Local operator-owned allowlist. No discovery, DNS probing, or automatic referral destinations.
 */
final class ReferralAllowlist {
    private ReferralAllowlist() {}

    static Set<Endpoint> read(Path dataDirectory) throws IOException {
        Objects.requireNonNull(dataDirectory);
        Path file = dataDirectory.resolve("referrals.allowlist");
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return Set.of();
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 16384) {
            throw new IOException("Invalid Hytale referrals.allowlist file");
        }
        Set<Endpoint> allowed = new LinkedHashSet<>();
        int lineNumber = 0;
        try (var lines = Files.newBufferedReader(file)) {
            for (String raw; (raw = lines.readLine()) != null;) {
                lineNumber++;
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (lineNumber > 512 || allowed.size() >= 128) {
                    throw new IOException("Hytale referrals.allowlist exceeds limit");
                }
                int colon = line.lastIndexOf(':');
                try {
                    if (colon < 1 || colon != line.indexOf(':')) {
                        throw new IllegalArgumentException("Expected host:port");
                    }
                    allowed.add(
                        new Endpoint(
                            line.substring(0, colon),
                            Integer.parseInt(line.substring(colon + 1))
                        )
                    );
                } catch (IllegalArgumentException malformed) {
                    throw new IOException(
                        "Invalid referral endpoint at line " + lineNumber,
                        malformed
                    );
                }
            }
        }
        return Set.copyOf(allowed);
    }
}
