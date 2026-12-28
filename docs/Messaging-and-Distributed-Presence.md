# Messaging and distributed presence

Choose transport explicitly. `messaging-api` defines the typed contracts, `messaging-codec` supplies strict bounded envelope encoding, and `messaging-runtime` owns inbound/outbound/deadline task scopes, listener registration, correlation, retries and deduplication. None starts a broker merely because its JAR is present.

A message envelope has a UUID, sender, optional recipient, namespaced topic, schema version, kind (event/request/reply/error), timestamp, TTL, optional correlation and immutable DataValue. A request only accepts a reply matching its authenticated source, recipient, topic/version and correlation. Remote stack traces are not part of the protocol.

## Select transport by delivery requirements

| Artifact | Delivery contract |
| --- | --- |
| messaging-valkey | Valkey binary Pub/Sub, transient best effort, no replay |
| messaging-rabbitmq | Ephemeral fanout; publisher confirms only broker acceptance |
| messaging-valkey-streams | Retained streams, consumer groups, recover pending delivery |
| messaging-rabbitmq-durable | Durable topic exchange/node queues, confirms, processing ACK, private retry and DLQ |
| messaging-auth-ed25519 | Cryptographic envelope authentication on any selected transport |
| messaging-valkey-inbox | Selective persistent event claim/renew/complete/release markers |
| messaging-channels | Text/object channels, annotated listeners, bounded TTL cache |

Transient transports may lose data during disconnects and do not guarantee every recipient consumed a publication. Durable transports are at-least-once, not exactly-once. ACK after processing (and for requests after response publication) does not make the broker transaction atomic with business effects. Retain durable idempotency keys inside the business transaction.

## Request/reply

```java
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.messaging.valkey.ValkeyTransport;
import me.blueslime.meteor.serialization.api.Codecs;
import me.blueslime.meteor.valkey.client.ValkeyClient;
import java.time.Duration;

var config = new ValkeyClient.Config(
    "localhost", 6379, null, null, 0, false, 4, Duration.ofSeconds(3)
);
try (var bus = MessagingRuntime.open(
    NamespacedKey.parse("network:lobby"),
    ValkeyTransport.connect(config, "example-network", Duration.ofSeconds(5)),
    MessagingLimits.defaults()
)) {
    var echo = new RequestTopic<>(
        NamespacedKey.parse("network:echo"),
        1,
        Codecs.STRING,
        Codecs.STRING
    );
    var registration = bus.respond(echo, (envelope, question) -> "Answer: " + question);

    bus.request(
        NamespacedKey.parse("network:proxy"),
        echo,
        "Hello",
        Duration.ofSeconds(3)
    ).whenComplete((value, failure) -> {
        // Handle detached results; no native SDK access from this callback.
    });
    // Keep bus and registration live throughout application operation.
}
```

Use unique stable node IDs, explicit per-network namespace, TLS, authenticated broker ACLs and application authorization. Request timeout or uncertain publication errors do not prove the recipient never acted. Deduplication is bounded by sender/UUID/TTL; conflicting bytes for a reused identity are rejected. Do not generate fresh IDs for uncertain retries.

For retained delivery register handlers **before** consumption using `MessagingRuntime.openConfigured`:

```java
var streams = ValkeyStreamTransport.connect(
    valkeyConfig, "production", node, ValkeyStreamTransport.Settings.defaults()
);
var bus = MessagingRuntime.openConfigured(node, streams, MessagingLimits.defaults(),
    service -> service.subscribe(topic, (envelope, payload) -> {
        // Apply an idempotent operation using envelope.id().
    }));
```

RabbitMQ's durable transport requires the target node's durable queue to have been provisioned for offline directed messages. Valkey streams retain data for configured groups; first-start broadcast replay is an explicit setting. Choose retention longer than envelope TTL/work requirements. Configure persistent, non-evicting Valkey and durable broker storage; a broker acknowledgement is not a physical disk guarantee by itself.

Retries classify temporary admission pressure as DEFER instead of spending handler-error budgets; poison failures eventually enter DLQ. Restore/replay is an administrator action. `ValkeyStreamsAdmin` inspects retained history/DLQ, backlog and explicitly rewinds only an offline group with no pending work or active consumers. Replays preserve original UUID/TTL.

The optional durable inbox is selective per topic/envelope. It owns a lease, renews during handling, checks fingerprints, and records completion across restart. Loss of lease prevents claiming a confirmed completion. A crash between the business effect and inbox completion can repeat the effect. Never claim exactly-once.

## Channels

`messaging-channels` supports typed `TextChannel`, `ObjectChannel<T>`, `ChannelRegistry` and `@ChannelListener`. The registry prelinks handlers at registration and can bind several explicitly supplied buses without owning them. `ChannelCache<K,V>` offers bounded LRU and monotonic TTL expiration. Old object names must be explicitly mapped to a codec via `LegacyChannelBridge`; no class-name loading from wire bytes. Ephemeral v3 delivery cannot acquire historical durable identity by hashing content.

## Distributed player presence

`minecraft-network-messaging` ingests bounded fragmented heartbeat snapshots. It assembles a full snapshot before publication, deduplicates player UUIDs across backend/proxy reports and selects freshest backend observations. Lease expiry is monotonic on receiver. Fresh zero players is different from unknown/no data; stale/offline nodes do not contribute to fresh count. Coverage/conflict/freshness are explicit.

Use `DistributedPresence` and `PresenceHostFeature` with explicit role, node ID, roster, optional backend directory, bus, periodic timer and bounded lease. Ping readers see an immutable detached view; they never contact a broker.

For multi-host strict fencing choose `minecraft-network-presence-valkey` and a shared `ValkeyPresenceEpochAuthority`, or the shared durable-filesystem authority where appropriate. Protocol v2 uses monotonically acquired epochs per logical node and validates publication/receipt. Replaced nodes cannot renew old presence. Never mix independently reset counters, v1 unfenced publishers and a strict v2 network. A shared authority must survive restarts/backups without rolling epochs backward.

## Distributed transfer

Choose `minecraft-transfer-queue` for an optional bounded policy layer and `minecraft-transfer-messaging` to delegate from backend to an authorized proxy. Mount `ProxyTransferEndpoint` on the proxy and `DistributedTransferService` on a backend with its exact proxy ID, session-aware roster and timeout. Authenticate transport (for example Ed25519), allowlist target destinations and enforce sender-to-backend mapping.

A grant ties one transfer to the original source and proxy session; reconnect invalidates it. Receipt status distinguishes confirmed connection, dispatched request, terminal rejection and uncertain outcome. Query an uncertain receipt without resending the move. The proxy ledger is bounded/local, not persistent across restarts; a lost receipt is not evidence a movement failed.
