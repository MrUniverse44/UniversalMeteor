package me.blueslime.meteor.examples;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.TaskLimits;
import me.blueslime.meteor.serialization.api.Codecs;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.codec.*;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.storage.yaml.YamlDocumentStore;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/** Runnable storage example using separate neutral module JARs, a typed codec and YAML engine. */
public final class StorageExample {
    record Account(
        String id,
        int balance,
        List<String> tags
    ) {}

    static final StorageField<String> ID = StorageField.id(Codecs.STRING);
    static final StorageField<Integer> BALANCE = StorageField.required("balance", Codecs.INT);
    static final StorageField<List<String>> TAGS = StorageField.required("tags", Codecs.list(Codecs.STRING));
    static final StorageCodec<Account, String> CODEC = StorageCodecs.builder(
        Account.class,
        NamespacedKey.parse("demo:accounts"),
        1,
        ID,
        Account::id,
        values -> new Account(
            values.get(ID),
            values.get(BALANCE),
            values.get(TAGS)
        )
    )
        .field(BALANCE, Account::balance)
        .field(TAGS, Account::tags)
        .build();

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        long revision;
        try (var runtime = StorageRuntime.virtual("demo-storage", TaskLimits.of(4, 16))) {
            var repository = runtime.open(CODEC, YamlDocumentStore.open(root, CODEC.schema()));
            var initial = repository
                .insert(new Account("Justin", 100, List.of()))
                .current()
                .orElseThrow();
            var mutation = StorageMutation.builder()
                .expectRevision(initial.revision())
                .when(BALANCE.gte(50))
                .increment(BALANCE, -50)
                .addUnique(TAGS, "member")
                .build();
            var updated = repository
                .mutateAsync("Justin", mutation)
                .await(Duration.ofSeconds(5))
                .orThrow();
            if (!updated.applied() || updated.current().orElseThrow().value().balance() != 50) {
                throw new AssertionError(updated);
            }
            revision = updated.current().orElseThrow().revision();
            var query = StorageQuery.where(BALANCE.gte(50))
                .orderBy(BALANCE, StorageQuery.Direction.DESC)
                .page(10, 0);
            if (repository.query(query).items().size() != 1
                || repository.count(ID.eq("Justin")) != 1) {
                throw new AssertionError("typed query");
            }
        }
        try (var runtime = StorageRuntime.virtual("demo-storage-reopen", TaskLimits.of(4, 16))) {
            var repository = runtime.open(CODEC, YamlDocumentStore.open(root, CODEC.schema()));
            var saved = repository.find("Justin").orElseThrow();
            if (saved.revision() != revision
                || saved.value().balance() != 50
                || !saved.value().tags().equals(List.of("member"))) {
                throw new AssertionError(saved);
            }
        }
        System.out.println(
            "Storage: typed codec, async conditional mutation, query, durable YAML revision and reopen OK"
        );
    }
}
