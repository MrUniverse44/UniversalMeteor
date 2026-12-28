import me.blueslime.meteor.minecraft.ui.api.MenuDefinition;
import me.blueslime.meteor.actions.compiler.ActionCompiler;
import me.blueslime.meteor.bukkit.core.BukkitCore;
import me.blueslime.meteor.bukkit.menus.*;
import me.blueslime.meteor.bukkit.players.BukkitPlayers;
import me.blueslime.meteor.minecraft.items.api.ItemDefinition;
import me.blueslime.meteor.bukkit.interactions.BukkitInteractions;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.platforms.runtime.host.PlatformHost;
import me.blueslime.meteor.text.api.Text;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.util.*;

/** Call create on classic Bukkit onEnable, giveMenuItem on entity lane, host.close on onDisable. */
public final class BukkitGameplayExample {
    private static final NamespacedKey ITEM = NamespacedKey.parse("example:menu-item"),
        MENU = NamespacedKey.parse("example:menu");
    private static final ItemDefinition item = new ItemDefinition(
        ITEM,
        "COMPASS",
        1,
        c -> Text.plain("Open menu"),
        List.of(),
        false,
        Optional.empty(),
        Optional.empty()
    );

    public static PlatformHost create(Plugin owner) {
        var host = BukkitCore.builder(owner, MeteorIdentity.of("example:gameplay", "1.0.0"))
            .feature(
                BukkitPlayers.feature(
                    owner,
                    new ServerId(NamespacedKey.parse("example:lobby")),
                    1000
                )
            )
            .feature(
                BukkitGameplay.feature(
                    owner,
                    BukkitGameplay.Settings.safeDefaults()
                )
            )
            .build()
            .start();
        var services = host.context().services().require(BukkitGameplay.Services.class);
        var compilation = new ActionCompiler.Compilation(
            ExpressionSchema.standard(Map.of()),
            Set.of(),
            (id, c) -> Optional.empty(),
            ExpressionRuntime.standard()
        );
        var compiler = services.compiler(List.of());
        var message = compiler.compile(List.of("message: &aClicked!"), compilation);
        var open = compiler.compile(List.of("menu: example:menu"), compilation);
        services.menus()
            .replace(
                List.of(
                    new MenuDefinition(
                        MENU,
                        1,
                        c -> Text.plain("Example menu"),
                        Map.of(
                            4,
                            new MenuDefinition.Button(
                                item,
                                c -> true,
                                message
                            )
                        )
                    )
                )
            );
        services.interactions()
            .replace(
                Map.of(
                    ITEM,
                    List.of(
                        new BukkitInteractions.Rule(
                            BukkitInteractions.Trigger.RIGHT,
                            c -> true,
                            open,
                            true
                        )
                            .allowCancelledAir()
                    )
                )
            );
        return host;
    }

    public static void giveMenuItem(PlatformHost host, Player player) {
        var services = host.context().services().require(BukkitGameplay.Services.class);
        services.inventories()
            .apply(player, services.capture().apply(player), Map.of(0, item), false);
    }
}
