package me.blueslime.meteor.storage.migration.valkey;

import io.valkey.Jedis;
import io.valkey.params.ScanParams;
import me.blueslime.meteor.storage.migration.*;
import java.util.*;

/**
 * Read v3 Redis layouts via compatible Valkey client. Validates authoritative ID set, per-entity
 * extras sets and forward aliases, including orphan keys. Finite-TTL keys are rejected rather than
 * silently importing an expiring record as permanent.
 */
public final class ValkeyLegacySource {
    private ValkeyLegacySource() {}

    public static LegacySnapshot read(
        Jedis client,
        String prefix,
        String simpleClass,
        MigrationLimits limits
    ) {
        Objects.requireNonNull(client);
        if (prefix == null
            || !prefix.matches("[A-Za-z0-9_.:-]{1,128}")
            || simpleClass == null
            || !simpleClass.matches("[A-Za-z0-9_$]{1,128}")) {
            throw new IllegalArgumentException(
                "Specify literal v3 prefix and simple class name (no glob characters)"
            );
        }
        String root = prefix + ":" + simpleClass + ":", idsKey = prefix + ":ids:" + simpleClass;
        String names = root + "StringNaming:", extrasRoot = idsKey + ":extras:";
        var budget = new ScanBudget(limits);
        var ids = set(client, idsKey, limits.records(), budget);
        var out = LegacySnapshot.builder(limits);
        var expectedNames = new HashMap<String, String>();
        for (String id : ids) {
            if (id.isEmpty() || id.startsWith("StringNaming:")) {
                throw new IllegalArgumentException("Ambiguous legacy Redis identifier");
            }
            byte[] payload = get(client, root + id, limits.recordBytes());
            out.addJson(id, root + id, payload, false);
            for (String alias : set(client, extrasRoot + id, limits.aliases(), budget)) {
                if (!alias.equals(LegacyValues.normalizedAlias(alias))
                    || expectedNames.putIfAbsent(alias, id) != null) {
                    throw new IllegalArgumentException("Inconsistent legacy Redis extras index");
                }
                if (expectedNames.size() > limits.aliases()) {
                    throw new IllegalArgumentException("Legacy alias count limit");
                }
                String actual = LegacyValues.utf8(get(client, names + alias, limits.recordBytes()));
                if (!id.equals(actual)) {
                    throw new IllegalArgumentException("Legacy Redis naming reference mismatch");
                }
                out.addAlias(alias, id);
            }
        }
        // Verify that no entity or alias key was omitted by a stale authoritative set.
        for (String key : scan(
            client,
            root + "*",
            Math.addExact(limits.records(), limits.aliases()),
            budget
        )) {
            if (key.startsWith(names)) {
                if (!expectedNames.containsKey(key.substring(names.length()))) {
                    throw new IllegalArgumentException("Orphan legacy Redis naming key");
                }
            } else if (!ids.contains(key.substring(root.length()))) {
                throw new IllegalArgumentException("Orphan legacy Redis entity key");
            }
        }
        for (String key : scan(client, extrasRoot + "*", limits.records(), budget)) {
            if (!ids.contains(key.substring(extrasRoot.length()))) {
                throw new IllegalArgumentException("Orphan legacy Redis extras index");
            }
        }
        return out.build();
    }

    private static byte[] get(Jedis client, String key, int max) {
        if (!client.type(key).equals("string")
            || client.pttl(key) != -1
            || client.strlen(key) > max) {
            throw new IllegalArgumentException(
                "Missing, expiring, wrong-type or oversized legacy Redis key"
            );
        }
        byte[] value = client.get(LegacyValues.utf8(key));
        if (value == null || value.length > max) {
            throw new IllegalArgumentException("Legacy Redis key changed/oversized");
        }
        return value;
    }

    private static Set<String> set(Jedis client, String key, int max, ScanBudget budget) {
        String type = client.type(key);
        if (type.equals("none")) {
            return Set.of();
        }
        if (!type.equals("set") || client.pttl(key) != -1 || client.scard(key) > max) {
            throw new IllegalArgumentException("Invalid or oversized legacy Redis set");
        }
        var values = new HashSet<String>();
        byte[] cursor = LegacyValues.utf8("0");
        int attempts = 0;
        do {
            var page = client.sscan(LegacyValues.utf8(key), cursor, new ScanParams().count(256));
            cursor = page.getCursorAsBytes();
            for (byte[] value : page.getResult()) {
                String decoded = budget.decode(value);
                if (values.add(decoded)) {
                    budget.charge(value.length);
                }
                if (values.size() > max) {
                    throw new IllegalArgumentException("Legacy Redis set limit");
                }
            }
            if (++attempts > 1_000_000) {
                throw new IllegalArgumentException("Legacy Redis scan iteration limit");
            }
        } while (!Arrays.equals(cursor, LegacyValues.utf8("0")));
        return values;
    }

    private static Set<String> scan(Jedis client, String pattern, int max, ScanBudget budget) {
        var keys = new HashSet<String>();
        byte[] cursor = LegacyValues.utf8("0");
        int attempts = 0;
        do {
            var page = client.scan(
                cursor,
                new ScanParams().count(256).match(LegacyValues.utf8(pattern))
            );
            cursor = page.getCursorAsBytes();
            for (byte[] value : page.getResult()) {
                String decoded = budget.decode(value);
                if (keys.add(decoded)) {
                    budget.charge(value.length);
                }
                if (keys.size() > max) {
                    throw new IllegalArgumentException("Legacy Redis key count limit");
                }
            }
            if (++attempts > 1_000_000) {
                throw new IllegalArgumentException("Legacy Redis scan iteration limit");
            }
        } while (!Arrays.equals(cursor, LegacyValues.utf8("0")));
        return keys;
    }

    private static final class ScanBudget {
        private final MigrationLimits limits;
        private long used;

        ScanBudget(MigrationLimits limits) {
            this.limits = Objects.requireNonNull(limits);
        }

        String decode(byte[] value) {
            if (value.length > limits.recordBytes()) {
                throw new IllegalArgumentException("Legacy Redis key/member size limit");
            }
            return LegacyValues.utf8(value);
        }

        void charge(int length) {
            if (length > limits.totalBytes() - used) {
                throw new IllegalArgumentException("Legacy Redis scan byte limit");
            }
            used += length;
        }
    }
}
