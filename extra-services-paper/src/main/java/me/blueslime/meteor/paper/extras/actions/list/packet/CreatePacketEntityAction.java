package me.blueslime.meteor.paper.extras.actions.list.packet;

import me.blueslime.meteor.paper.extras.actions.api.Action;
import me.blueslime.meteor.paper.extras.actions.api.ActionInstruction;
import me.blueslime.meteor.paper.extras.actions.api.ActionResult;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionCompileContext;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionNode;
import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;
import me.blueslime.meteor.paper.extras.runtime.context.LocationSnapshot;

import java.time.Duration;
import java.util.Set;

public final class CreatePacketEntityAction implements Action {

    private final PacketEntityService service;

    public CreatePacketEntityAction(PacketEntityService service) {
        this.service = service;
    }

    @Override
    public String id() { return "create-packet-entity"; }

    @Override
    public Set<String> aliases() { return Set.of("spawn-packet-entity"); }

    @Override
    public boolean handlesAfterAttribute() { return true; }

    @Override
    public ActionInstruction compile(ActionNode node, ActionCompileContext compile) {
        if (node.attribute("after") != null || node.attribute("at") != null) {
            throw new IllegalArgumentException("Create packet entities first; at=/after= is intended for set/destroy");
        }
        String key = node.attribute("with-id", node.attribute("id"));
        if (key == null || key.isBlank()) throw new IllegalArgumentException("create-packet-entity requires id= or with-id=");
        RuntimeValue<String> alias = compile.values().compileString(key);
        RuntimeValue<String> type = PacketActionValues.string(node, compile, "type", "ARMOR_STAND");
        RuntimeValue<String> audience = PacketActionValues.string(node, compile, "for", "actioner");
        RuntimeValue<LocationSnapshot> location = PacketActionValues.location(node, compile, false);
        RuntimeValue<Double> radius = compile.values().compileDouble(node.attribute("radius"), 16d);
        RuntimeValue<Double> vertical = compile.values().compileDouble(node.attribute("vertical-radius"), 16d);
        RuntimeValue<Duration> ttl = compile.values().compileDuration(node.attribute("ttl", "60s"));
        boolean async = node.booleanAttribute("async", true);
        return context -> {
            service.create(context, alias.resolve(context), type.resolve(context),
                    location.resolve(context), audience.resolve(context),
                    radius.resolve(context), vertical.resolve(context), async, ttl.resolve(context));
            return ActionResult.CONTINUE;
        };
    }
}
