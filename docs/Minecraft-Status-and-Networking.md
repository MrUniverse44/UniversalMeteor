# Minecraft status and networking

This group handles detached player rosters, prepared status replies, explicit backend probes and player movement. None of it requires messaging or storage for a local status server.

## Player presence

Use `minecraft-players-api/runtime` and a matching native feature. `PlayerDirectory` exposes an immutable revisioned roster, UUID/name lookup, and detached player identity, session token, world/backend/locale where known. A session token distinguishes a reconnect from a stale callback with the same UUID. No Player, IP or SDK handle crosses the neutral boundary. `LocalPlayers` updates by revision; compare snapshots rather than assuming cross-thread event delivery order.

Native features capture presence on the authorized lane. Location is a snapshot, not automatic tracking of every movement; refresh explicitly when freshness matters. Visibility/vanish must come from a configured provider, not guessed from a name.

## Prepared status

`minecraft-status-api` and `minecraft-status-runtime` provide immutable `StatusSnapshot`, `StatusRules`, and a host `StatusPublisher`. The snapshot includes styled description, version/protocol, optional player counts/sample and icon. Missing section means hidden where the adapter supports hiding; it is not zero.

```java
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.text.api.Text;
import java.util.*;
import java.time.Duration;

StatusPublisher publisher = host.context().services().require(StatusPublisher.class);
PlayerDirectory players = host.context().services().require(PlayerDirectory.class);
int online = players.snapshot().players().size();

var fallback = new StatusSnapshot(
    Text.plain("UniversalMeteor"),
    new StatusSnapshot.Version("Meteor", 767),
    Optional.of(new StatusSnapshot.Players(online, 100, List.of())),
    Optional.empty()
);
publisher.publish(new StatusRules(
    List.of(), fallback, Duration.ofSeconds(5), Duration.ofSeconds(10)
));
```

Run publication on the adapter's required preparation affinity. Rules match exact/wildcard host, protocol and optional locale (native ping often has no locale). Priority/ID give deterministic resolution; unknown metadata does not match a restrictive rule. A fresh generation with TTL and bounded stale window may use its last known good representation, then configured fallback. Build native description/icon objects before atomic publication. A ping should not parse/format placeholder expressions, open disk, query a database or contact other servers.

| Adapter | Supported projection |
| --- | --- |
| Bukkit classic | Legacy description, editable max players and supported icon; preserves unsupported online/sample/version fields |
| Paper | Adventure description, counts/sample/hide, version display and icon; real protocol preserved by default |
| Velocity | Adventure, counts/sample/hide, version and icon; preserves native mod info unless explicit supported override |
| BungeeCord | Native proxy ping fields within SDK capability |
| PacketEvents optional | Prepared response packet preserving unknown/foreign fields; response-only adapter cannot determine virtual host |

`StatusFields` distinguishes DEFAULT, PRESERVE and REMOVE for optional player/icon sections, and controls description, version label and protocol writes. Read the adapter's `StatusCapabilities` before requiring a field or a request selector. A REMOVE policy is rejected if the adapter does not explicitly support it. To preserve the actual server protocol, leave it untouched using the appropriate field policy.

Use exactly one status adapter on a host. Do not force impossible capabilities or advertise a fake protocol as a translation implementation. See [PixelMOTD Integration](PixelMOTD-Integration) for the hot path.

## Backends and status probes

`minecraft-network-api/runtime` provides detached backend metadata, health observations and incarnation IDs. Native proxy registration updates the directory without polling by default. `minecraft-network-host` lets a non-proxy/standalone application provide explicit configured backends instead.

Select `minecraft-status-client` and `minecraft-network-probe` for Java TCP status handshake/query (1.7+ status protocol), bounded UTF-8/VarInts/packet sizes and cancellation-aware monotonic budgets. The deadline includes admission queue, DNS, connect, write, read and parsing. DNS work that cannot be physically stopped remains accounted for. An endpoint is explicit; there is no automatic network scanning or SRV discovery. Elapsed exchange is not a separate ping/pong RTT.

`minecraft-network-probe-host` composes directory and probes, optionally a `ProbeLoop` with periodic bounded work, TTL, jitter and exponential backoff. Old probe results cannot resurrect a retired backend incarnation. State distinguishes health (REACHABLE/UNREACHABLE/UNKNOWN), freshness and failure phase; a successful TCP connect with invalid status is not a proof of server health. Cancellation/saturation does not mark a backend falsely down. Keep polling opt-in and use explicit endpoint allowlists.

## Transfer

`minecraft-transfer-api/runtime` bounds outstanding work and permits one in-flight request per player. Exact results include requested/connected, already connected, busy, denied, unsupported, offline and failed. Native direct client transfers are requests, not proof of remote connection. Bukkit supports modern direct client transfer, proxy backend routing uses configured native server identity, and Folia uses current entity affinity. Not all SDKs offer both mechanisms.

For durable network coordination, use explicit distributed presence, proxy RPC and transfer modules; see [Messaging and Distributed Presence](Messaging-and-Distributed-Presence). Never resolve a disconnected player's operation against a new session with the same UUID.
