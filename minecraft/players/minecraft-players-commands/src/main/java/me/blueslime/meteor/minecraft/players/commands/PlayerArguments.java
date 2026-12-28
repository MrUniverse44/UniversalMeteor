package me.blueslime.meteor.minecraft.players.commands;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.players.api.*;
import java.util.*;

/** Detached player arguments, never a blocking native/offline lookup from parsing or suggestion. */
public final class PlayerArguments {
    private PlayerArguments() {}

    public record OfflinePlayer(
        PlayerId id,
        String name
    ) {
        public OfflinePlayer {
            Objects.requireNonNull(id);
            Objects.requireNonNull(name);
        }
    }

    public interface OfflineIndex {
        Optional<OfflinePlayer> byId(PlayerId id);

        List<OfflinePlayer> byName(String name);

        /** Only bounded cached candidates. No remote DB or network query. */
        List<String> suggest(String prefix);
    }

    public static ArgumentType<PlayerSnapshot> online(PlayerDirectory directory) {
        Objects.requireNonNull(directory);
        return new ArgumentType<>() {
            @Override
            public PlayerSnapshot parse(String input) throws ArgumentParseException {
                var id = playerId(input);
                if (id.isPresent()) {
                    return directory
                        .find(id.orElseThrow())
                        .orElseThrow(() -> new ArgumentParseException("Player is not online"));
                }
                var matches = directory.findByName(input);
                if (matches.size() != 1) {
                    throw new ArgumentParseException(
                        matches.isEmpty()
                            ? "Player is not online"
                            : "Name is ambiguous; use UUID"
                    );
                }
                return matches.getFirst();
            }

            @Override
            public ArgumentSyntax syntax() {
                return ArgumentSyntax.word();
            }

            @Override
            public List<String> suggest(
                CommandSource source,
                ArgumentValues parsed,
                String prefix
            ) {
                return directory.snapshot().players().values().stream()
                    .map(PlayerSnapshot::name)
                    .filter(name -> name.regionMatches(true, 0, prefix, 0, prefix.length()))
                    .distinct()
                    .sorted()
                    .limit(128)
                    .toList();
            }
        };
    }

    public static ArgumentType<PlayerId> onlineId(PlayerDirectory directory) {
        var snapshots = online(directory);
        return new ArgumentType<>() {
            @Override
            public PlayerId parse(String input) throws ArgumentParseException {
                return snapshots.parse(input).id();
            }

            @Override
            public ArgumentSyntax syntax() {
                return snapshots.syntax();
            }

            @Override
            public List<String> suggest(
                CommandSource source,
                ArgumentValues parsed,
                String prefix
            ) {
                return snapshots.suggest(source, parsed, prefix);
            }
        };
    }

    public static ArgumentType<OfflinePlayer> offline(OfflineIndex index) {
        Objects.requireNonNull(index);
        return new ArgumentType<>() {
            @Override
            public OfflinePlayer parse(String input) throws ArgumentParseException {
                var id = playerId(input);
                if (id.isPresent()) {
                    return index.byId(id.orElseThrow())
                        .orElseThrow(() -> new ArgumentParseException("Unknown cached player"));
                }
                var matches = index.byName(input);
                if (matches.size() != 1) {
                    throw new ArgumentParseException(
                        matches.isEmpty()
                            ? "Unknown cached player"
                            : "Name is ambiguous; use UUID"
                    );
                }
                return matches.getFirst();
            }

            @Override
            public ArgumentSyntax syntax() {
                return ArgumentSyntax.word();
            }

            @Override
            public List<String> suggest(
                CommandSource source,
                ArgumentValues parsed,
                String prefix
            ) {
                return index.suggest(prefix);
            }
        };
    }

    private static Optional<PlayerId> playerId(String input) {
        try {
            return Optional.of(new PlayerId(ArgumentTypes.UUID_TYPE.parse(input)));
        } catch (ArgumentParseException ex) {
            return Optional.empty();
        }
    }
}
