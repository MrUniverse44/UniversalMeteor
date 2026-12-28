package me.blueslime.meteor.examples;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.players.runtime.*;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.runtime.*;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.runtime.*;
import me.blueslime.meteor.placeholders.api.*;
import me.blueslime.meteor.text.api.Text;
import me.blueslime.meteor.text.compiler.TextCompiler;
import me.blueslime.meteor.text.legacy.LegacyText;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** SDK-free PixelMOTD reference: compile once, publish snapshots, never refresh during ping. */
public final class MinecraftStatusExample {
    public static void main(String[] args) throws Exception {
        var compiler = new TextCompiler();
        var schema = ExpressionSchema.standard(Map.of("online", Expression.Type.NUMBER));
        var template = new CompiledStatusTemplate(
            compiler.compile(
                "&aMeteor &7| &f${= online} online\n&b${server.name}",
                schema,
                Set.of("server.name")
            ),
            compiler.compile("Meteor v4", schema, Set.of()),
            767,
            Optional.empty()
        );
        try (var events = new EventBus();
            var players = new LocalPlayers(events, 100);
            var router = new StatusRouter<String>(
                s -> new LegacyText(true).render(s.description())
            )) {
            var id = new PlayerId(UUID.randomUUID());
            players.join(
                new PlayerSnapshot(
                    id,
                    UUID.randomUUID(),
                    "Example",
                    Optional.empty(),
                    Optional.empty(),
                    Locale.ROOT,
                    Instant.now()
                )
            );
            int online = players.snapshot().players().size();
            var snapshot = template.render(
                (key, c) -> Optional.of("Lobby"),
                PlaceholderContext.empty(),
                ExpressionRuntime.standard(),
                Map.of("online", Expression.Value.of(BigDecimal.valueOf(online))),
                Optional.of(new StatusSnapshot.Players(online, 100, List.of()))
            );
            var fallback = new StatusSnapshot(
                Text.plain("Meteor"),
                snapshot.version(),
                Optional.empty(),
                Optional.empty()
            );
            var match = new StatusRules.Match(
                Optional.of("play.example.test"),
                OptionalInt.empty(),
                Optional.empty()
            );
            router.replace(
                new StatusRules(
                    List.of(new StatusRules.Rule("main", 1, match, snapshot)),
                    fallback,
                    Duration.ofSeconds(5),
                    Duration.ofSeconds(5)
                )
            );
            var response = router.select(
                new StatusRequest(
                    "play.example.test",
                    OptionalInt.of(767),
                    Optional.empty()
                )
            )
                .orElseThrow();
            if (response.snapshot().players().orElseThrow().online() != 1
                || !response.nativePresentation().contains("1 online")) {
                throw new AssertionError(response);
            }
            if (!router.select(StatusRequest.unknown())
                .orElseThrow()
                .snapshot()
                .description()
                .plain()
                .equals("Meteor")) {
                throw new AssertionError("fallback");
            }
        }
        System.out.println(
            "Minecraft: detached presence, cached template, prepared status, host selection and fallback OK"
        );
    }
}
