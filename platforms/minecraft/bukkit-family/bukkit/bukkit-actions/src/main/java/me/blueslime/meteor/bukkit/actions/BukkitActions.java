package me.blueslime.meteor.bukkit.actions;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.actions.compiler.*;
import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.transfer.api.*;
import me.blueslime.meteor.text.legacy.LegacyText;
import org.bukkit.*;
import org.bukkit.entity.Player;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/**
 * Native action factories. Command policies are explicit and default to deny when the caller
 * supplies no permission.
 */
public final class BukkitActions {
    public interface MenuPort {
        void open(Player player, NamespacedKey menu);

        void close(Player player);

        default NamespacedKey resolve(String menu) {
            return NamespacedKey.parse(menu);
        }

        default void open(Player player, NamespacedKey menu, ActionContext context) {
            open(player, menu);
        }

        default void close(Player player, ActionContext context) {
            close(player);
        }
    }

    private final BukkitExecution execution;
    private final Optional<TransferService> transfer;
    private final Optional<MenuPort> menus;
    private final Predicate<String> consolePolicy, playerPolicy;
    private final LegacyText renderer = new LegacyText(true);

    private record Cooldown(
        UUID player,
        String key
    ) {}

    private final Map<Cooldown, Long> cooldowns = new HashMap<>();

    public BukkitActions(
        BukkitExecution execution,
        Optional<TransferService> transfer,
        Optional<MenuPort> menus,
        Predicate<String> consolePolicy,
        Predicate<String> playerPolicy
    ) {
        this.execution = Objects.requireNonNull(execution);
        this.transfer = Objects.requireNonNull(transfer);
        this.menus = Objects.requireNonNull(menus);
        this.consolePolicy = Objects.requireNonNull(consolePolicy);
        this.playerPolicy = Objects.requireNonNull(playerPolicy);
    }

    private static ActionInstruction.Result ok() {
        return ActionInstruction.Result.CONTINUE;
    }

    private ActionInstruction playerText(
        ActionNode n,
        ActionCompiler.Compilation c,
        BiConsumer<Player, String> operation
    ) {
        n.only();
        var text = c.text(n.payload());
        return ctx -> {
            String value = renderer.render(text.apply(ctx));
            return () -> execution.player(
                ctx,
                p -> {
                    operation.accept(p, value);
                    return ok();
                }
            );
        };
    }

    private static String command(String value, Predicate<String> policy) {
        String s = value.strip();
        if (s.startsWith("/")) {
            s = s.substring(1);
        }
        if (s.isBlank()
            || s.length() > 2048
            || s.chars().anyMatch(Character::isISOControl)
            || !policy.test(s)) {
            throw new SecurityException("Command rejected");
        }
        return s;
    }

    public List<ActionCompiler.Definition> definitions() {
        return List.of(
            new ActionCompiler.Definition(
                "message",
                Set.of("msg"),
                (n, c) -> playerText(n, c, Player::sendMessage),
                true
            ),
            new ActionCompiler.Definition(
                "actionbar",
                Set.of("action-bar"),
                (n, c) -> playerText(
                    n,
                    c,
                    (p, v) -> p.spigot()
                        .sendMessage(
                            ChatMessageType.ACTION_BAR,
                            TextComponent.fromLegacyText(v)
                        )
                ),
                true
            ),
            new ActionCompiler.Definition(
                "chat",
                Set.of(),
                (n, c) -> playerText(
                    n,
                    c,
                    (p, v) -> {
                        if (v.startsWith("/")
                            || v.chars()
                                .anyMatch(Character::isISOControl)) {
                            throw new SecurityException(
                                "Chat command/control characters denied"
                            );
                        }
                        p.chat(v);
                    }
                )
            ),
            new ActionCompiler.Definition(
                "player-command",
                Set.of("command"),
                (n, c) -> {
                    n.only();
                    var text = c.text(n.payload());
                    return ctx -> {
                        String value = command(text.apply(ctx).plain(), playerPolicy);
                        return () -> execution.player(
                            ctx,
                            p -> {
                                if (!p.performCommand(value)) {
                                    throw new IllegalStateException(
                                        "Player command not handled"
                                    );
                                }
                                return ok();
                            }
                        );
                    };
                }
            ),
            new ActionCompiler.Definition(
                "console",
                Set.of("console-command"),
                (n, c) -> {
                    n.only();
                    var text = c.text(n.payload());
                    return ctx -> {
                        String value = command(text.apply(ctx).plain(), consolePolicy);
                        return () -> execution.global(
                            ctx,
                            () -> {
                                if (!Bukkit.dispatchCommand(
                                    Bukkit.getConsoleSender(),
                                    value
                                )) {
                                    throw new IllegalStateException(
                                        "Console command not handled"
                                    );
                                }
                                return ok();
                            }
                        );
                    };
                }
            ),
            new ActionCompiler.Definition(
                "play-sound",
                Set.of("sound"),
                (n, c) -> {
                    n.only("volume", "pitch", "category", "name", "sound");
                    String[] parts = n.payload().split(",", -1);
                    String key = n.get("name", n.get("sound", parts[0].strip()));
                    if (key.isBlank() || parts.length > 3) {
                        throw new IllegalArgumentException("Invalid sound action");
                    }
                    var sound = c.text(key);
                    var volume = c.value(
                        n.get(
                            "volume",
                            parts.length > 1 ? parts[1].strip() : "1"
                        ),
                        me.blueslime.meteor.expressions.api.Expression.Type.NUMBER
                    );
                    var pitch = c.value(
                        n.get(
                            "pitch",
                            parts.length > 2 ? parts[2].strip() : "1"
                        ),
                        me.blueslime.meteor.expressions.api.Expression.Type.NUMBER
                    );
                    var category = SoundCategory.valueOf(
                        n.get("category", "MASTER").toUpperCase(Locale.ROOT)
                    );
                    return ctx -> {
                        String value = sound.apply(ctx).plain();
                        float v = number(volume.apply(ctx).number().toPlainString(), 0, 16),
                            p = number(pitch.apply(ctx).number().toPlainString(), 0, 2);
                        return () -> execution.player(
                            ctx,
                            player -> {
                                if (value.matches("[A-Z0-9_]+")) {
                                    player.playSound(
                                        player.getLocation(),
                                        Sound.valueOf(value),
                                        category,
                                        v,
                                        p
                                    );
                                } else {
                                    player.playSound(
                                        player.getLocation(),
                                        value,
                                        category,
                                        v,
                                        p
                                    );
                                }
                                return ok();
                            }
                        );
                    };
                },
                true
            ),
            new ActionCompiler.Definition(
                "title",
                Set.of(),
                (n, c) -> {
                    n.only("subtitle", "fade-in", "stay", "fade-out");
                    var text = c.text(n.payload());
                    var subtitle = c.text(n.get("subtitle", ""));
                    int in = ticks(n.get("fade-in", "10")),
                        stay = ticks(n.get("stay", "70")),
                        out = ticks(n.get("fade-out", "20"));
                    return ctx -> {
                        String t = renderer.render(text.apply(ctx)),
                            s = renderer.render(subtitle.apply(ctx));
                        return () -> execution.player(
                            ctx,
                            p -> {
                                p.sendTitle(t, s, in, stay, out);
                                return ok();
                            }
                        );
                    };
                },
                true
            ),
            new ActionCompiler.Definition(
                "menu",
                Set.of("open-menu"),
                (n, c) -> {
                    n.only("id", "menu", "to", "player");
                    String[] parts = n.payload().split(",", 2);
                    var text = c.text(n.get("id", n.get("menu", parts[0].strip())));
                    var target = c.text(
                        n.get(
                            "to",
                            n.get(
                                "player",
                                parts.length == 2
                                    ? parts[1].strip()
                                    : ""
                            )
                        )
                    );
                    var port = menus.orElseThrow(
                        () -> new IllegalStateException(
                            "Menu capability unavailable"
                        )
                    );
                    return ctx -> {
                        var key = port.resolve(text.apply(ctx).plain());
                        String requested = target.apply(ctx).plain();
                        if (!requested.isBlank()
                            && !requested.equalsIgnoreCase(
                                ctx.attributes().getOrDefault("name", "")
                            )
                            && !requested.equals(ctx.requirePlayer().toString())) {
                            throw new SecurityException(
                                "Menu action is limited to original player session"
                            );
                        }
                        return () -> execution.player(
                            ctx,
                            p -> {
                                port.open(p, key, ctx);
                                return ok();
                            }
                        );
                    };
                }
            ),
            new ActionCompiler.Definition(
                "close-menu",
                Set.of(),
                (n, c) -> {
                    n.only();
                    var port = menus.orElseThrow(
                        () -> new IllegalStateException(
                            "Menu capability unavailable"
                        )
                    );
                    return ctx -> () -> execution.player(
                        ctx,
                        p -> {
                            port.close(p, ctx);
                            return ok();
                        }
                    );
                }
            ),
            new ActionCompiler.Definition(
                "server",
                Set.of("transfer", "connect"),
                (n, c) -> {
                    n.only("id", "host", "port");
                    boolean direct = n.attributes().containsKey("host")
                        || n.attributes().containsKey("port");
                    if (direct) {
                        if (n.attributes().containsKey("id") || !n.payload().isBlank()) {
                            throw new IllegalArgumentException(
                                "Use host/port OR backend id"
                            );
                        }
                        var endpoint = TransferTargets.direct(
                            n.required("host"),
                            n.required("port")
                        )
                            .endpoint();
                        // Direct Bukkit transfer runs in the original player session lane,
                        // not via delayed UUID lookup.
                        return ctx -> () -> execution.player(
                            ctx,
                            p -> {
                                p.transfer(
                                    endpoint.host(),
                                    endpoint.port()
                                );
                                return ok();
                            }
                        );
                    }
                    var svc = transfer.orElseThrow(
                        () -> new IllegalStateException(
                            "Backend routing capability unavailable"
                        )
                    );
                    var text = c.text(n.get("id", n.payload()));
                    return ctx -> {
                        var target = TransferTargets.backend(text.apply(ctx).plain());
                        return () -> {
                            execution.check(ctx);
                            return svc.transfer(
                                new TransferRequest(
                                    new PlayerId(ctx.requirePlayer()),
                                    target
                                )
                            )
                                .thenApply(
                                    r -> switch (r.status()) {
                                    case CONNECTED,
                                        REQUESTED,
                                        ALREADY_CONNECTED ->
                                        ok();
                                    default ->
                                        throw new IllegalStateException(
                                            "Transfer "
                                                + r
                                                    .status()
                                        );
                                    }
                                );
                        };
                    };
                }
            ),
            new ActionCompiler.Definition(
                "cooldown",
                Set.of(),
                (n, c) -> {
                    n.only("id", "duration");
                    String key = n.get("id", n.payload());
                    if (key.isBlank() || key.length() > 128) {
                        throw new IllegalArgumentException("Invalid cooldown ID");
                    }
                    var delay = c.delay(n.get("duration", "1s"));
                    return ctx -> () -> CompletableFuture.completedFuture(
                        admit(ctx, key, delay.resolve(ctx))
                            ? ok()
                            : ActionInstruction.Result.STOP
                    );
                }
            )
        );
    }

    private static float number(String s, float min, float max) {
        float n = Float.parseFloat(s);
        if (!Float.isFinite(n) || n < min || n > max) {
            throw new IllegalArgumentException("Invalid value");
        }
        return n;
    }

    private static int ticks(String s) {
        int n = Integer.parseInt(s);
        if (n < 0 || n > 12000) {
            throw new IllegalArgumentException("Invalid ticks");
        }
        return n;
    }

    private synchronized boolean admit(ActionContext ctx, String key, Duration delay) {
        execution.check(ctx);
        long now = System.nanoTime();
        cooldowns.values().removeIf(v -> v - now <= 0);
        var k = new Cooldown(ctx.requirePlayer(), key);
        if (cooldowns.containsKey(k) || cooldowns.size() >= 16384) {
            return false;
        }
        cooldowns.put(k, now + delay.toNanos());
        return true;
    }
}
