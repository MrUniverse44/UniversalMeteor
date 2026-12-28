package me.blueslime.meteor.bukkit.language;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.placeholders.api.*;
import me.blueslime.meteor.text.api.Text;
import me.blueslime.meteor.text.legacy.LegacyText;
import me.blueslime.meteor.text.localization.MessageCatalog;
import java.util.*;
import java.util.concurrent.CompletionStage;

public final class BukkitLanguage {
    private final java.util.function.Supplier<MessageCatalog.View> catalog;
    private final PlaceholderLookup placeholders;
    private final ExpressionRuntime expressions;
    private final BukkitExecution execution;
    private final Locale fallback;
    private final LegacyText renderer = new LegacyText(true);

    public BukkitLanguage(
        MessageCatalog catalog,
        PlaceholderLookup placeholders,
        ExpressionRuntime expressions,
        BukkitExecution execution,
        Locale fallback
    ) {
        this(
            Objects.requireNonNull(catalog)::snapshot,
            placeholders,
            expressions,
            execution,
            fallback
        );
    }

    /**
     * Supplier permits atomically replacing an entire language bundle without recreating native
     * services.
     */
    public BukkitLanguage(
        java.util.function.Supplier<MessageCatalog.View> catalog,
        PlaceholderLookup placeholders,
        ExpressionRuntime expressions,
        BukkitExecution execution,
        Locale fallback
    ) {
        this.catalog = Objects.requireNonNull(catalog);
        this.placeholders = Objects.requireNonNull(placeholders);
        this.expressions = Objects.requireNonNull(expressions);
        this.execution = Objects.requireNonNull(execution);
        this.fallback = Objects.requireNonNull(fallback);
    }

    public Text render(MessageCatalog.Key key, ActionContext context) {
        var locale = Locale.forLanguageTag(
            context.attributes()
                .getOrDefault("locale", fallback.toLanguageTag())
                .replace('_', '-')
        );
        return catalog.get()
            .template(locale, key)
            .render(
                placeholders,
                new PlaceholderContext(
                    context.player(),
                    Optional.empty(),
                    Optional.empty(),
                    context.attributes()
                ),
                expressions,
                context.variables()
            );
    }

    public CompletionStage<Void> send(MessageCatalog.Key key, ActionContext context) {
        String message = renderer.render(render(key, context));
        return execution.player(
            context,
            p -> {
                p.sendMessage(message);
                return null;
            }
        );
    }
}
