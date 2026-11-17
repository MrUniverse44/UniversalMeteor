package me.blueslime.meteor.paper.extras.actions.list.packet;

import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEffect;
import me.blueslime.meteor.paper.extras.actions.api.Action;
import me.blueslime.meteor.paper.extras.actions.api.ActionInstruction;
import me.blueslime.meteor.paper.extras.actions.api.PreparedActionInstruction;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionCompileContext;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionNode;
import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;
import me.blueslime.meteor.paper.extras.runtime.context.LocationSnapshot;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Clientbound level/world events using PacketEvents, not Bukkit's Effect API. */
public final class PlayVisualEffectAction implements Action {

    private static final Map<String, Integer> EVENTS = Map.ofEntries(
        Map.entry("CLICK1", 1000), Map.entry("CLICK2", 1001),
        Map.entry("BOW_FIRE", 1002), Map.entry("DOOR_TOGGLE", 1003),
        Map.entry("EXTINGUISH", 1004),
        Map.entry("SMOKE", 2000), Map.entry("BLOCK_BREAK", 2001),
        Map.entry("POTION_BREAK", 2002), Map.entry("ENDER_SIGNAL", 2003),
        Map.entry("MOBSPAWNER_FLAMES", 2004), Map.entry("BONEMEAL_GROW", 2005),
        Map.entry("DRAGON_BREATH", 2006), Map.entry("INSTANT_POTION_BREAK", 2007)
    );

    private final PacketEntityService viewers;

    public PlayVisualEffectAction(PacketEntityService viewers) {
        this.viewers = viewers;
    }

    @Override
    public String id() {
        return "play-effect";
    }

    @Override
    public Set<String> aliases() {
        return Set.of("world-effect", "effect");
    }

    @Override
    public ActionInstruction compile(ActionNode node, ActionCompileContext compiler) {
        String inputType = node.attribute("type", node.attribute("name", "ENDER_SIGNAL"));
        boolean dynamic = inputType.contains("${") || inputType.contains("%");
        Integer fixed = dynamic ? null : resolveEvent(inputType);
        RuntimeValue<String> type = dynamic ? compiler.values().compileString(inputType) : null;
        RuntimeValue<LocationSnapshot> location = PacketActionValues.location(node, compiler, false);
        RuntimeValue<String> audience = PacketActionValues.string(node, compiler, "for", "actioner");
        RuntimeValue<Double> radius = compiler.values().compileDouble(node.attribute("radius"), 24d);
        RuntimeValue<Double> vertical = compiler.values().compileDouble(node.attribute("vertical-radius"), 24d);
        RuntimeValue<Integer> data = compiler.values().compileInt(node.attribute("data"), 0);
        boolean global = node.booleanAttribute("global", false);
        boolean async = node.booleanAttribute("async", true);
        return new PreparedActionInstruction() {
            @Override public Runnable prepare(me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext context) throws Exception {
                int event = fixed != null ? fixed : resolveEvent(type.resolve(context));
                LocationSnapshot point = location.resolve(context);
                double r = radius.resolve(context), vr = vertical.resolve(context);
                int payload = data.resolve(context);
                Set<UUID> recipients = viewers.viewers(context, point, audience.resolve(context), r, vr);
                Vector3i position = new Vector3i((int) Math.floor(point.x()),
                        (int) Math.floor(point.y()), (int) Math.floor(point.z()));
                return () -> viewers.sendVisual(context, recipients, async,
                        () -> new WrapperPlayServerEffect(event, position, payload, global));
            }
        };
    }

    private static int resolveEvent(String raw) {
        String key = raw.strip().toUpperCase(Locale.ROOT).replace('-', '_');
        Integer id = EVENTS.get(key);
        if (id != null) return id;
        try {
            int number = Integer.parseInt(key);
            // Known Minecraft level-event range. Numeric IDs are intentionally explicit.
            if (number >= 1000 && number <= 3999) return number;
        } catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException("Unsupported packet level-event: " + raw
                + ". Use a known name or a numeric protocol event ID (1000..3999).");
    }
}
