package me.blueslime.meteor.paper.extras.actions.list.packet;

import me.blueslime.meteor.paper.extras.actions.api.Action;
import me.blueslime.meteor.paper.extras.actions.api.ActionInstruction;
import me.blueslime.meteor.paper.extras.actions.api.ActionResult;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionCompileContext;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionNode;
import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;
import me.blueslime.meteor.paper.extras.runtime.context.LocationSnapshot;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A single unified set-packet-entity action; compatibility aliases cover the
 * more verbose names. Multiple metadata keys can be set in one instruction.
 */
public final class SetPacketEntityAction implements Action {

    private static final List<String> PROPERTIES = List.of(
        "scale", "display-name", "custom-name-visible", "text", "invisible",
        "glowing", "silent", "no-gravity", "skull"
    );

    private final PacketEntityService service;

    public SetPacketEntityAction(PacketEntityService service) {
        this.service = service;
    }

    @Override
    public String id() {
        return "set-packet-entity";
    }

    @Override

    public boolean handlesAfterAttribute() {
        return true;
    }

    @Override
    public Set<String> aliases() {
        return Set.of(
            "set-packet-entity-attribute", "set-packet-entity-display-name",
            "set-packet-entity-custom-name-visible", "set-packet-entity-location",
            "set-packet-entity-skull"
        );
    }

    @Override
    public ActionInstruction compile(ActionNode node, ActionCompileContext compile) {
        String key = node.attribute("with-id", node.attribute("id"));
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Missing with-id= on set-packet-entity");
        RuntimeValue<String> alias = compile.values().compileString(key);
        RuntimeValue<Duration> after = PacketActionValues.after(node, compile);
        boolean async = node.booleanAttribute("async", true);

        List<Mutation> mutations = new ArrayList<>();
        String explicit = node.attribute("attribute");
        if (explicit != null && !explicit.isBlank()) {
            RuntimeValue<String> property = compile.values().compileString(explicit);
            RuntimeValue<String> value = compile.values().compileString(node.attribute("value", ""));
            // When attribute is a compile-time numeric property, parse the
            // number expression at compilation. Dynamic attribute identifiers
            // are still supported, but should use numeric properties explicitly.
            RuntimeValue<Double> numeric = explicit.equalsIgnoreCase("scale")
                    ? compile.values().compileDouble(node.attribute("value", "")) : null;
            mutations.add((context, entity) -> {
                String resolvedProperty = property.resolve(context);
                String resolvedValue = numeric != null
                        ? Double.toString(numeric.resolve(context)) : value.resolve(context);
                if (resolvedProperty.equalsIgnoreCase("skull")) {
                    var helmet = service.textures().packetHead(context, resolvedValue);
                    return () -> service.helmetPacket(context, entity, helmet, async);
                }
                return () -> service.metadata(context, entity, resolvedProperty, resolvedValue, async);
            });
        } else if (node.type().startsWith("set-packet-entity-")
                && !node.type().equals("set-packet-entity-location")) {
            String property = node.type().substring("set-packet-entity-".length());
            if (property.equals("attribute")) {
                throw new IllegalArgumentException("set-packet-entity-attribute requires attribute= and value=");
            }
            RuntimeValue<String> value = compile.values().compileString(node.attribute("value", ""));
            mutations.add((context, entity) -> {
                String resolved = value.resolve(context);
                if (property.equals("skull")) {
                        var helmet = service.textures().packetHead(context, resolved);
                        return () -> service.helmetPacket(context, entity, helmet, async);
                    }
                    return () -> apply(context, entity, property, resolved, async);
            });
        } else {
            for (String property : PROPERTIES) {
                String template = node.attribute(property);
                if (template == null) continue;
                // <set-packet-entity display-name with-id=... value="...">
                if (template.equals("true") && node.attribute("value") != null) {
                    template = node.attribute("value");
                }
                RuntimeValue<String> value = compile.values().compileString(template);
                // Numeric attributes must use the same precompiled arithmetic
                // expressions as locations; no parsing in delayed tasks.
                RuntimeValue<Double> number = property.equals("scale")
                        ? compile.values().compileDouble(template) : null;
                mutations.add((context, entity) -> {
                    String resolved = number == null ? value.resolve(context)
                            : Double.toString(number.resolve(context));
                    if (property.equals("skull")) {
                        var helmet = service.textures().packetHead(context, resolved);
                        return () -> service.helmetPacket(context, entity, helmet, async);
                    }
                    return () -> apply(context, entity, property, resolved, async);
                });
            }
        }
        boolean containsLocation = node.attributes().keySet().stream()
                .anyMatch(name -> name.startsWith("location-") || name.startsWith("offset-"));
        if (containsLocation) {
            RuntimeValue<LocationSnapshot> position = PacketActionValues.location(node, compile, true,
                    context -> {
                        try {
                            return service.require(context, alias.resolve(context)).location();
                        } catch (Exception e) {
                            throw new RuntimeException(
                                new IllegalArgumentException("set-packet-entity can't find the correct location for context: '" + String.join(",", node.attributes().entrySet().stream().map(et -> et.getKey() + ":" + et.getValue()).collect(Collectors.toSet())) + "'", e)
                            );
                        }
                    });
            mutations.add((context, entity) -> {
                LocationSnapshot captured = position.resolve(context);
                return () -> service.teleport(context, entity, captured, async);
            });
        }
        if (mutations.isEmpty()) {
            throw new IllegalArgumentException("set-packet-entity requires a property or location");
        }
        return context -> {
            String resolvedAlias = alias.resolve(context);
            PacketEntityService.VirtualEntity entity = service.require(context, resolvedAlias);
            Duration delay = after.resolve(context);
            // Capture every dynamic value before scheduling; timed frames do
            // not invoke PlaceholderAPI, trig functions or template parsers.
            List<Runnable> prepared = new ArrayList<>(mutations.size());
            for (Mutation mutation : mutations) prepared.add(mutation.prepare(context, entity));
            service.schedule(context, delay, () -> {
                if (!service.isCurrent(context, resolvedAlias, entity)) return;
                for (Runnable mutation : prepared) mutation.run();
            });
            return ActionResult.CONTINUE;
        };
    }

    private void apply(me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext context,
                       PacketEntityService.VirtualEntity entity,
                       String property, String value, boolean async) {
        if (property.equals("skull")) {
            service.helmet(context, entity, service.textures().head(context, value), async);
        } else {
            service.metadata(context, entity, property, value, async);
        }
    }

    @FunctionalInterface
    private interface Mutation {
        Runnable prepare(me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext context,
                         PacketEntityService.VirtualEntity entity) throws Exception;
    }
}
