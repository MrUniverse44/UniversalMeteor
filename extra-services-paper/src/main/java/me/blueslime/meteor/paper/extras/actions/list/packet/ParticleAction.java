package me.blueslime.meteor.paper.extras.actions.list.packet;

import com.github.retrooper.packetevents.protocol.particle.Particle;
import com.github.retrooper.packetevents.protocol.particle.data.ParticleDustData;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleType;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import me.blueslime.meteor.paper.extras.actions.api.Action;
import me.blueslime.meteor.paper.extras.actions.api.ActionInstruction;
import me.blueslime.meteor.paper.extras.actions.api.PreparedActionInstruction;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionCompileContext;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionNode;
import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;
import me.blueslime.meteor.paper.extras.runtime.context.LocationSnapshot;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** PacketEvents particle emission; no Bukkit particle calls or world entities. */
public final class ParticleAction implements Action {
    private final PacketEntityService service;
    public ParticleAction(PacketEntityService service) { this.service = service; }
    @Override public String id() { return "particle"; }
    @Override public Set<String> aliases() { return Set.of("particles", "spawn-particle", "visual-effect"); }

    @Override public ActionInstruction compile(ActionNode node, ActionCompileContext compiler) {
        String name = node.attribute("type", node.attribute("name", "END_ROD"));
        boolean dynamic = name.contains("${") || name.contains("%");
        ParticleType<?> fixed = dynamic ? null : lookup(name);
        RuntimeValue<String> type = dynamic ? compiler.values().compileString(name) : null;
        RuntimeValue<LocationSnapshot> location = PacketActionValues.location(node, compiler, false);
        RuntimeValue<String> audience = PacketActionValues.string(node, compiler, "for", "actioner");
        RuntimeValue<Double> radius = compiler.values().compileDouble(node.attribute("radius"), 24d);
        RuntimeValue<Double> vertical = compiler.values().compileDouble(node.attribute("vertical-radius"), 24d);
        RuntimeValue<Integer> count = compiler.values().compileInt(node.attribute("count"), 1);
        RuntimeValue<Double> dx = compiler.values().compileDouble(node.attribute("offset-x"), 0d);
        RuntimeValue<Double> dy = compiler.values().compileDouble(node.attribute("offset-y"), 0d);
        RuntimeValue<Double> dz = compiler.values().compileDouble(node.attribute("offset-z"), 0d);
        RuntimeValue<Double> speed = compiler.values().compileDouble(node.attribute("extra"), 0d);
        RuntimeValue<Integer> red = compiler.values().compileInt(node.attribute("red"), 255);
        RuntimeValue<Integer> green = compiler.values().compileInt(node.attribute("green"), 255);
        RuntimeValue<Integer> blue = compiler.values().compileInt(node.attribute("blue"), 255);
        RuntimeValue<Double> dustSize = compiler.values().compileDouble(node.attribute("size"), 1d);
        boolean force = node.booleanAttribute("force", false);
        boolean async = node.booleanAttribute("async", true);
        return new PreparedActionInstruction() {
            @Override public Runnable prepare(me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext context) throws Exception {
                ParticleType<?> particleType = fixed != null ? fixed : lookup(type.resolve(context));
                LocationSnapshot point = location.resolve(context);
                String target = audience.resolve(context);
                double r = radius.resolve(context), vr = vertical.resolve(context);
                int amount = count.resolve(context);
                double ox = dx.resolve(context), oy = dy.resolve(context), oz = dz.resolve(context);
                double velocity = speed.resolve(context);
                if (amount < 0 || amount > 128) throw new IllegalArgumentException("Particle count must be 0..128");
                if (!bounded(ox, 16) || !bounded(oy, 16) || !bounded(oz, 16) || !bounded(velocity, 10))
                    throw new IllegalArgumentException("Particle offset or extra exceeds limits");
                Particle<?> particle;
                if (particleType == ParticleTypes.DUST) {
                    int rr = red.resolve(context), gg = green.resolve(context), bb = blue.resolve(context);
                    double size = dustSize.resolve(context);
                    if (rr < 0 || gg < 0 || bb < 0 || rr > 255 || gg > 255 || bb > 255
                            || !Double.isFinite(size) || size <= 0 || size > 4)
                        throw new IllegalArgumentException("Invalid DUST color or size");
                    particle = new Particle<>(ParticleTypes.DUST, new ParticleDustData((float) size, rr, gg, bb));
                } else {
                    // These particle types need additional typed packet data.
                    // Never emit an invalid payload silently.
                    rejectUnsupportedData(particleType);
                    particle = new Particle<>(particleType);
                }
                Set<UUID> recipients = service.viewers(context, point, target, r, vr);
                Vector3d position = new Vector3d(point.x(), point.y(), point.z());
                Vector3f offsets = new Vector3f((float) ox, (float) oy, (float) oz);
                return () -> service.sendVisual(context, recipients, async,
                        () -> new WrapperPlayServerParticle(particle, force, position, offsets, (float) velocity, amount));
            }
        };
    }

    private static void rejectUnsupportedData(ParticleType<?> type) {
        // ParticleEvents' data-bearing types have dedicated serializers.
        if (type == ParticleTypes.BLOCK || type == ParticleTypes.FALLING_DUST ||
                type == ParticleTypes.ITEM ||
                type == ParticleTypes.DUST_COLOR_TRANSITION || type == ParticleTypes.VIBRATION ||
                type == ParticleTypes.SCULK_CHARGE || type == ParticleTypes.SHRIEK ||
                type == ParticleTypes.ENTITY_EFFECT || type == ParticleTypes.EFFECT ||
                type == ParticleTypes.DRAGON_BREATH)
            throw new IllegalArgumentException("Particle " + type + " requires typed data not yet supported by this Action");
    }

    private static ParticleType<?> lookup(String raw) {
        String key = raw.strip().toLowerCase(Locale.ROOT).replace('-', '_');
        ParticleType<?> type = ParticleTypes.getByName(key);
        if (type == null && !key.startsWith("minecraft:")) type = ParticleTypes.getByName("minecraft:" + key);
        if (type == null) throw new IllegalArgumentException("Unknown PacketEvents particle: " + raw);
        rejectUnsupportedDataUnlessDust(type);
        return type;
    }
    private static void rejectUnsupportedDataUnlessDust(ParticleType<?> type) {
        if (type != ParticleTypes.DUST) rejectUnsupportedData(type);
    }
    private static boolean bounded(double v, double bound) {
        return Double.isFinite(v) && Math.abs(v) <= bound;
    }
}
