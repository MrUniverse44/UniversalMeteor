package me.blueslime.meteor.storage.valkey;

import me.blueslime.meteor.valkey.client.ValkeyClient;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.serialization.api.DataValue;
import io.valkey.params.ScanParams;
import io.valkey.exceptions.JedisException;
import java.util.*;

/**
 * Single-node Valkey hash CAS, versioned exact lex scalar indexes and unique references. Same-slot
 * keys, preflight all predictable conflicts before Lua mutations. A server/OOM failure mid-script
 * remains operationally uncertain. Scripts are not rollback transactions.
 */
public final class ValkeyStorage implements RemoteDocumentStore.Backend {
    // KEYS meta/docs/projection/lex/unique. ARGV collection/schema/limit/fingerprint.
    private static final String TYPES = """
        local function typed(k,t)
          local x=redis.call('TYPE',k).ok
          return x=='none' or x==t
        end
        if not typed(KEYS[1],'hash') or not typed(KEYS[2],'hash') or not typed(KEYS[3],'hash') or not typed(KEYS[4],'zset') or not typed(KEYS[5],'hash') then return 'CORRUPT' end
        local function metadata()
          return redis.call('HGET',KEYS[1],'collection')==ARGV[1] and redis.call('HGET',KEYS[1],'schema')==ARGV[2] and redis.call('HGET',KEYS[1],'limit')==ARGV[3]
        end
        local function current()
          return metadata() and redis.call('HGET',KEYS[1],'projection')==ARGV[4]
        end
        """;
    private static final String INIT = TYPES
        + """
            if redis.call('EXISTS',KEYS[1])==0 then
              if redis.call('EXISTS',KEYS[2],KEYS[3],KEYS[4],KEYS[5])~=0 then return 'CORRUPT' end
              redis.call('HSET',KEYS[1],'collection',ARGV[1],'schema',ARGV[2],'limit',ARGV[3],'clock','0','projection',ARGV[4])
            end
            if not metadata() then return 'MISMATCH' end
            local clock=redis.call('HGET',KEYS[1],'clock')
            if not clock or not string.match(clock,'^%d+$') then return 'CORRUPT' end
            if not current() then
              if redis.call('HLEN',KEYS[2])~=0 then return 'UPGRADE' end
              redis.call('DEL',KEYS[3],KEYS[4],KEYS[5])
              redis.call('HSET',KEYS[1],'projection',ARGV[4])
            end
            if redis.call('HLEN',KEYS[2])~=redis.call('HLEN',KEYS[3]) then return 'CORRUPT' end
            if redis.call('ZCARD',KEYS[4])<redis.call('HLEN',KEYS[2])*tonumber(ARGV[5]) then return 'CORRUPT' end
            return 'OK'
            """;
    private static final String HELPERS = TYPES
        + """
            local function projection(raw,h)
              if not raw then return nil end
              local ok,p=pcall(cjson.decode,raw)
              if not ok or type(p)~='table' or type(p.m)~='table' or type(p.u)~='table' or #p.m>224 or #p.u>128 then return nil end
              local members={} local unique={}
              for _,v in ipairs(p.m) do
                if type(v)~='string' or #v>1200 or string.sub(v,-64)~=h or members[v] then return nil end
                members[v]=true
              end
              for _,v in ipairs(p.u) do
                if type(v)~='string' or #v>1200 or unique[v] then return nil end
                unique[v]=true
              end
              return p,members,unique
            end
            local function revision(raw) if raw then return string.match(raw,'^(%d+)\\n') end return nil end
            local function verifyOld(h,old)
              local raw=redis.call('HGET',KEYS[3],h)
              if not old then if raw then return nil end return {m={},u={}}, {}, {} end
              local p,m,u=projection(raw,h)
              if not p or p.r~=revision(old) then return nil end
              for _,v in ipairs(p.m) do if redis.call('ZSCORE',KEYS[4],v)~='0' then return nil end end
              for _,v in ipairs(p.u) do if redis.call('HGET',KEYS[5],v)~=h then return nil end end
              return p,m,u
            end
            """;
    private static final String READ = HELPERS
        + """
            if not current() then return 'LAYOUT' end
            local raw=redis.call('HGET',KEYS[2],ARGV[5])
            if raw then
              local p=projection(redis.call('HGET',KEYS[3],ARGV[5]),ARGV[5])
              if not p or p.r~=revision(raw) then return 'CORRUPT' end
            end
            return raw
            """;
    private static final String WRITE = HELPERS
        + """
            if not current() then return 'LAYOUT' end
            local h=ARGV[5] local old=redis.call('HGET',KEYS[2],h)
            local rev=revision(old) or '0'
            if old and rev=='0' then return 'CORRUPT' end
            if rev~=ARGV[6] then return 'CONFLICT' end
            if ARGV[7]=='D' and not old then return 'CONFLICT' end
            if not old and redis.call('HLEN',KEYS[2])>=tonumber(ARGV[3]) then return 'FULL' end
            local prior,pm,pu=verifyOld(h,old)
            if not prior then return 'CORRUPT' end
            local next,nm,nu=projection(ARGV[9],h)
            if not next then return 'CORRUPT' end
            for _,v in ipairs(next.u) do
              local owner=redis.call('HGET',KEYS[5],v)
              if owner and owner~=h then return 'UNIQUE' end
              if owner==h and not pu[v] then return 'CORRUPT' end
            end
            for _,v in ipairs(next.m) do if not pm[v] and redis.call('ZSCORE',KEYS[4],v) then return 'CORRUPT' end end
            local clock=redis.call('HGET',KEYS[1],'clock')
            if not clock or not string.match(clock,'^%d+$') then return 'CORRUPT' end
            if clock=='9223372036854775807' then return 'FULL' end
            redis.call('HINCRBY',KEYS[1],'clock',1)
            local newrev=redis.call('HGET',KEYS[1],'clock')
            for _,v in ipairs(prior.m) do if not nm[v] then redis.call('ZREM',KEYS[4],v) end end
            for _,v in ipairs(prior.u) do if not nu[v] then redis.call('HDEL',KEYS[5],v) end end
            for _,v in ipairs(next.m) do if not pm[v] then redis.call('ZADD',KEYS[4],0,v) end end
            for _,v in ipairs(next.u) do if not pu[v] then redis.call('HSET',KEYS[5],v,h) end end
            if ARGV[7]=='D' then
              redis.call('HDEL',KEYS[2],h) redis.call('HDEL',KEYS[3],h)
            else
              next.r=newrev
              redis.call('HSET',KEYS[3],h,cjson.encode(next))
              redis.call('HSET',KEYS[2],h,newrev..'\\n'..ARGV[8])
            end
            return newrev
            """;
    private static final String COUNT = TYPES
        + """
            if not current() then return 'LAYOUT' end
            if ARGV[5]=='ALL' then return redis.call('HLEN',KEYS[2]) end
            local total=0
            for i=1,tonumber(ARGV[5]) do total=total+redis.call('ZLEXCOUNT',KEYS[4],ARGV[2*i+4],ARGV[2*i+5]) end
            return total
            """;
    private static final String CANDIDATES = HELPERS
        + """
            if not current() then return {'LAYOUT'} end
            local result={'OK'} local seen={} local count=0 local bytes=0
            for i=1,tonumber(ARGV[7]) do
              local members=redis.call('ZRANGEBYLEX',KEYS[4],ARGV[2*i+6],ARGV[2*i+7],'LIMIT',0,tonumber(ARGV[5])+1)
              for _,v in ipairs(members) do
                local h=string.sub(v,-64)
                if not seen[h] then
                  count=count+1
                  if count>tonumber(ARGV[5]) then return {'FULL'} end
                  local raw=redis.call('HGET',KEYS[2],h)
                  if not raw then return {'CORRUPT'} end
                  local old,m,u=verifyOld(h,raw)
                  if not old or not m[v] then return {'CORRUPT'} end
                  bytes=bytes+#raw
                  if bytes>tonumber(ARGV[6]) then return {'FULL'} end
                  seen[h]=true table.insert(result,h) table.insert(result,raw)
                end
              end
            end
            return result
            """;
    private static final String LOOKUP = HELPERS
        + """
            if not current() then return {'LAYOUT'} end
            local h=redis.call('HGET',KEYS[5],ARGV[5])
            if not h then return {'OK'} end
            local raw=redis.call('HGET',KEYS[2],h)
            if not raw then return {'CORRUPT'} end
            local old,m,u=verifyOld(h,raw)
            if not old or not u[ARGV[5]] then return {'CORRUPT'} end
            return {'OK',h,raw}
            """;
    private static final String REBUILD_START = TYPES
        + """
            if not metadata() then return 'MISMATCH' end
            redis.call('HSET',KEYS[1],'projection','rebuilding') redis.call('DEL',KEYS[3],KEYS[4],KEYS[5])
            return 'OK'
            """;
    private static final String REBUILD_ROW = HELPERS
        + """
            if not metadata() or redis.call('HGET',KEYS[1],'projection')~='rebuilding' then return 'LAYOUT' end
            local h=ARGV[5] local raw=redis.call('HGET',KEYS[2],h)
            if not raw or raw~=ARGV[6] or not revision(raw) then return 'CORRUPT' end
            local p=projection(ARGV[7],h)
            if not p then return 'CORRUPT' end
            for _,v in ipairs(p.u) do local owner=redis.call('HGET',KEYS[5],v) if owner and owner~=h then return 'UNIQUE' end end
            for _,v in ipairs(p.u) do redis.call('HSET',KEYS[5],v,h) end
            for _,v in ipairs(p.m) do redis.call('ZADD',KEYS[4],0,v) end
            p.r=revision(raw) redis.call('HSET',KEYS[3],h,cjson.encode(p))
            return 'OK'
            """;
    private static final String REBUILD_FINISH = TYPES
        + """
            if not metadata() or redis.call('HGET',KEYS[1],'projection')~='rebuilding' then return 'LAYOUT' end
            if redis.call('HLEN',KEYS[2])~=redis.call('HLEN',KEYS[3]) or redis.call('ZCARD',KEYS[4])<redis.call('HLEN',KEYS[2])*tonumber(ARGV[5]) then return 'CORRUPT' end
            redis.call('HSET',KEYS[1],'projection',ARGV[4])
            return 'OK'
            """;
    private final ValkeyClient client;
    private final boolean owned;
    private final StorageSchema schema;
    private final StorageLimits limits;
    private final StorageEncoding encoding;
    private final NativeIndex.Layout layout;
    private final String meta, docs, fingerprint;
    private final List<String> keys;

    private ValkeyStorage(
        ValkeyClient client,
        boolean owned,
        String namespace,
        StorageSchema schema,
        StorageLimits limits,
        ProjectionUpgrade upgrade
    ) {
        if (!Objects.requireNonNull(namespace).matches("[a-zA-Z0-9_.:-]{1,80}")) {
            throw new IllegalArgumentException("Invalid Valkey namespace");
        }
        this.client = Objects.requireNonNull(client);
        this.owned = owned;
        this.schema = schema;
        this.limits = limits;
        encoding = new StorageEncoding(schema, limits);
        layout = new NativeIndex.Layout(schema);
        fingerprint = "lex-v1:" + layout.fingerprint();
        String prefix = namespace + ":{" + StorageEncoding.collectionKey(schema) + "}";
        meta = prefix + ":meta";
        docs = prefix + ":docs";
        keys = List.of(meta, docs, prefix + ":projection", prefix + ":lex", prefix + ":unique");
        Object result = eval(INIT, args(Integer.toString(layout.size())));
        if (upgrade == ProjectionUpgrade.REBUILD_OFFLINE
            && ("UPGRADE".equals(result) || "CORRUPT".equals(result) || "OK".equals(result))) {
            rebuild();
            result = eval(INIT, args(Integer.toString(layout.size())));
        }
        if ("UPGRADE".equals(result)) {
            throw new StorageException(
                StorageException.Code.UNSUPPORTED,
                "Valkey index layout differs; stop writers, back up and use REBUILD_OFFLINE"
            );
        }
        requireOk(result);
    }

    public static DocumentStore open(
        ValkeyClient client,
        String namespace,
        StorageSchema schema,
        StorageLimits limits
    ) {
        return open(client, namespace, schema, limits, ProjectionUpgrade.REQUIRE_CURRENT);
    }

    public static DocumentStore open(
        ValkeyClient client,
        String namespace,
        StorageSchema schema,
        StorageLimits limits,
        ProjectionUpgrade upgrade
    ) {
        return new RemoteDocumentStore(
            schema,
            limits,
            new ValkeyStorage(client, false, namespace, schema, limits, upgrade)
        );
    }

    public static DocumentStore connect(
        ValkeyClient.Config config,
        String namespace,
        StorageSchema schema,
        StorageLimits limits
    ) {
        return connect(config, namespace, schema, limits, ProjectionUpgrade.REQUIRE_CURRENT);
    }

    public static DocumentStore connect(
        ValkeyClient.Config config,
        String namespace,
        StorageSchema schema,
        StorageLimits limits,
        ProjectionUpgrade upgrade
    ) {
        var client = ValkeyClient.connect(config);
        try {
            return new RemoteDocumentStore(
                schema,
                limits,
                new ValkeyStorage(client, true, namespace, schema, limits, upgrade)
            );
        } catch (RuntimeException ex) {
            client.close();
            throw ex;
        }
    }

    private List<String> args(String... tail) {
        var result = new ArrayList<>(
            List.of(
                schema.collection().toString(),
                Integer.toString(schema.version()),
                Integer.toString(limits.maxDocuments()),
                fingerprint
            )
        );
        result.addAll(List.of(tail));
        return result;
    }

    private static <T> T call(java.util.function.Supplier<T> body) {
        try {
            return body.get();
        } catch (JedisException e) {
            throw new StorageException(
                StorageException.Code.IO,
                "Valkey command failed (write outcome may be uncertain)",
                e
            );
        }
    }

    private Object eval(String script, List<String> params) {
        return call(() -> client.execute(j -> j.eval(script, keys, params)));
    }

    private static void requireOk(Object result) {
        if ("OK".equals(result)) {
            return;
        }
        if ("UNIQUE".equals(result)) {
            throw new StorageException(
                StorageException.Code.CONSTRAINT,
                "Unique secondary key or alias already claimed"
            );
        }
        if ("FULL".equals(result)) {
            throw new StorageException(
                StorageException.Code.CAPACITY,
                "Valkey collection/candidate budget or revision exhausted"
            );
        }
        if ("LAYOUT".equals(result)) {
            throw new StorageException(
                StorageException.Code.OWNERSHIP,
                "Valkey projection layout changed"
            );
        }
        throw new StorageException(
            StorageException.Code.CORRUPT_DATA,
            "Valkey collection metadata/projection invalid"
        );
    }

    private void rebuild() {
        requireOk(eval(REBUILD_START, args()));
        String cursor = "0";
        long iterations = 0;
        do {
            if (++iterations > Math.max(100L, (long) limits.maxDocuments() * 4)) {
                throw new StorageException(
                    StorageException.Code.CAPACITY,
                    "Rebuild scan iteration limit"
                );
            }
            final String at = cursor;
            var page = call(() -> client.execute(j -> j.hscan(docs, at, new ScanParams().count(128))));
            cursor = page.getCursor();
            for (var entry : page.getResult()) {
                var row = decode(entry.getKey(), entry.getValue());
                var projected = ValkeyIndex.project(schema, layout, row.data(), entry.getKey());
                requireOk(
                    eval(
                        REBUILD_ROW,
                        args(entry.getKey(), entry.getValue(), projected.json())
                    )
                );
            }
        } while (!cursor.equals("0"));
        requireOk(eval(REBUILD_FINISH, args(Integer.toString(layout.size()))));
    }

    private StorageDocument decode(String hash, String raw) {
        try {
            int at = raw.indexOf('\n');
            if (at < 1) {
                throw new IllegalArgumentException("Missing revision");
            }
            long rev = Long.parseLong(raw.substring(0, at));
            return encoding.decode(hash, rev, raw.substring(at + 1));
        } catch (StorageException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Invalid Valkey record",
                e
            );
        }
    }

    public Optional<StorageDocument> read(StorageId id) {
        String hash = encoding.key(id);
        Object raw = eval(READ, args(hash));
        if (raw == null) {
            return Optional.empty();
        }
        if (!(raw instanceof String s) || s.indexOf('\n') < 1) {
            requireOk(raw);
            throw new StorageException(StorageException.Code.CORRUPT_DATA, "Invalid read result");
        }
        var doc = decode(hash, s);
        if (!doc.id().equals(id)) {
            throw new StorageException(StorageException.Code.CORRUPT_DATA, "Valkey ID collision");
        }
        return Optional.of(doc);
    }

    @Override
    public boolean supportsCount(StoragePredicate p) {
        return p instanceof StoragePredicate.All || ValkeyIndex.ranges(schema, p).isPresent();
    }

    @Override
    public OptionalLong count(StoragePredicate p) {
        if (p instanceof StoragePredicate.All) {
            return countAll();
        }
        var ranges = ValkeyIndex.ranges(schema, p);
        if (ranges.isEmpty()) {
            return OptionalLong.empty();
        }
        var params = args(Integer.toString(ranges.get().size()));
        for (var range : ranges.get()) {
            params.add(range.min());
            params.add(range.max());
        }
        return countResult(eval(COUNT, params));
    }

    @Override
    public OptionalLong countAll() {
        return countResult(eval(COUNT, args("ALL")));
    }

    private OptionalLong countResult(Object result) {
        if (result instanceof Long n) {
            return OptionalLong.of(n);
        }
        requireOk(result);
        throw new StorageException(StorageException.Code.CORRUPT_DATA, "Invalid count result");
    }

    @Override
    public boolean supportsCandidates(StoragePredicate predicate) {
        return ValkeyIndex.ranges(schema, predicate).isPresent();
    }

    @Override
    public Optional<List<StorageDocument>> candidates(StoragePredicate predicate, int max) {
        var ranges = ValkeyIndex.ranges(schema, predicate);
        if (ranges.isEmpty()) {
            return Optional.empty();
        }
        // A script is one atomic read snapshot. Bound both CPU and returned bytes.
        var params = args(
            Integer.toString(Math.min(max, 2048)),
            Long.toString(StorageEncoding.MAX_SCAN_BYTES),
            Integer.toString(ranges.get().size())
        );
        for (var range : ranges.get()) {
            params.add(range.min());
            params.add(range.max());
        }
        return Optional.of(rows(eval(CANDIDATES, params)));
    }

    @Override
    public Optional<StorageDocument> lookupUnique(UniqueKeys.Key key) {
        var rows = rows(eval(LOOKUP, args(ValkeyIndex.key(key))));
        if (rows.size() > 1) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Duplicate unique reference"
            );
        }
        return rows.stream().findFirst();
    }

    private List<StorageDocument> rows(Object reply) {
        if (!(reply instanceof List<?> list) || list.isEmpty()) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Invalid Valkey rows result"
            );
        }
        requireOk(list.getFirst());
        if (list.size() % 2 != 1) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Invalid Valkey row pairs"
            );
        }
        var rows = new ArrayList<StorageDocument>();
        for (int i = 1; i < list.size(); i += 2) {
            rows.add(decode((String) list.get(i), (String) list.get(i + 1)));
        }
        return List.copyOf(rows);
    }

    public List<StorageDocument> scan(int max) {
        return call(
            () -> client.execute(
                j -> {
                    if (!fingerprint.equals(j.hget(meta, "projection"))) {
                        throw new StorageException(
                            StorageException.Code.OWNERSHIP,
                            "Valkey layout changed"
                        );
                    }
                    if (j.hlen(docs) > max) {
                        throw new StorageException(
                            StorageException.Code.CAPACITY,
                            "Valkey scan count"
                        );
                    }
                    var rows = new LinkedHashMap<String, StorageDocument>();
                    long bytes = 0;
                    String cursor = "0";
                    long iterations = 0;
                    do {
                        if (++iterations > Math.max(100L, (long) max * 4)) {
                            throw new StorageException(
                                StorageException.Code.CAPACITY,
                                "Valkey scan iteration limit"
                            );
                        }
                        var page = j.hscan(docs, cursor, new ScanParams().count(256));
                        cursor = page.getCursor();
                        for (var e : page.getResult()) {
                            if (rows.size() >= max
                                && !rows.containsKey(e.getKey())) {
                                throw new StorageException(
                                    StorageException.Code.CAPACITY,
                                    "Valkey scan count"
                                );
                            }
                            bytes = StorageEncoding.addScanBytes(
                                bytes,
                                e.getValue()
                            );
                            rows.put(e.getKey(), decode(e.getKey(), e.getValue()));
                        }
                    } while (!cursor.equals("0"));
                    return List.copyOf(rows.values());
                }
            )
        );
    }

    public long write(StorageId id, long expected, DataValue.ObjectValue value, int max) {
        if (max != limits.maxDocuments()) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Valkey capacity mismatch"
            );
        }
        String hash = encoding.key(id);
        String payload = value == null ? "" : encoding.encode(value);
        String projected = (value == null
            ? new ValkeyIndex.Projection(List.of(), List.of())
            : ValkeyIndex.project(schema, layout, value, hash))
            .json();
        Object result;
        try {
            result = client.execute(
                j -> j.eval(
                    WRITE,
                    keys,
                    args(
                        hash,
                        Long.toString(expected),
                        value == null ? "D" : "W",
                        payload,
                        projected
                    )
                )
            );
        } catch (JedisException e) {
            throw new StorageException(
                StorageException.Code.COMMIT_UNKNOWN,
                "Valkey script outcome uncertain; reconcile",
                e
            );
        }
        if ("CONFLICT".equals(result)) {
            return 0;
        }
        if (result instanceof String s && s.matches("[1-9][0-9]*")) {
            try {
                return Long.parseLong(s);
            } catch (NumberFormatException e) {
                throw new StorageException(
                    StorageException.Code.CORRUPT_DATA,
                    "Invalid Valkey revision reply",
                    e
                );
            }
        }
        requireOk(result);
        throw new StorageException(
            StorageException.Code.CORRUPT_DATA,
            "Invalid Valkey revision reply"
        );
    }

    public void close() {
        if (owned) {
            client.close();
        }
    }
}
