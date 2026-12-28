package me.blueslime.meteor.minecraft.status.runtime;

import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.text.compiler.TextCompiler;
import me.blueslime.meteor.expressions.api.Expression.Value;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.placeholders.api.*;
import java.util.*;

/**
 * A PixelMOTD-oriented precompiled template. Resolve only detached inputs and cached placeholders.
 */
public record CompiledStatusTemplate(
    TextCompiler.Template motd,
    TextCompiler.Template version,
    int protocol,
    Optional<StatusSnapshot.Icon> icon
) {
    public CompiledStatusTemplate {
        Objects.requireNonNull(motd);
        Objects.requireNonNull(version);
        Objects.requireNonNull(icon);
    }

    public StatusSnapshot render(
        PlaceholderLookup cache,
        PlaceholderContext context,
        ExpressionRuntime expressions,
        Map<String, Value> variables,
        Optional<StatusSnapshot.Players> players
    ) {
        var description = motd.render(cache, context, expressions, variables);
        var versionText = version.render(cache, context, expressions, variables);
        return new StatusSnapshot(
            description,
            new StatusSnapshot.Version(versionText.plain(), protocol),
            players,
            icon
        );
    }
}
