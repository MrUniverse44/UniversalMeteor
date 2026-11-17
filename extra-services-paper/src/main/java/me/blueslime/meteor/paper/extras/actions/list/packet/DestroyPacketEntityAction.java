package me.blueslime.meteor.paper.extras.actions.list.packet;

import me.blueslime.meteor.paper.extras.actions.api.Action;
import me.blueslime.meteor.paper.extras.actions.api.ActionInstruction;
import me.blueslime.meteor.paper.extras.actions.api.ActionResult;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionCompileContext;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionNode;
import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;

import java.time.Duration;
import java.util.Set;

public final class DestroyPacketEntityAction implements Action {

    private final PacketEntityService service;

    public DestroyPacketEntityAction(PacketEntityService service) { this.service = service; }

    @Override
    public String id() { return "destroy-packet-entity"; }

    @Override
    public Set<String> aliases() { return Set.of("remove-packet-entity"); }

    @Override
    public boolean handlesAfterAttribute() { return true; }

    @Override
    public ActionInstruction compile(ActionNode node, ActionCompileContext compile) {
        String key = node.attribute("with-id", node.attribute("id"));
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Missing with-id= on destroy-packet-entity");
        RuntimeValue<String> alias = compile.values().compileString(key);
        RuntimeValue<Duration> after = PacketActionValues.after(node, compile);
        boolean async = node.booleanAttribute("async", true);
        return context -> {
            String resolvedAlias = alias.resolve(context);
            PacketEntityService.VirtualEntity entity = service.require(context, resolvedAlias);
            service.schedule(context, after.resolve(context),
                    () -> service.destroyCaptured(context, resolvedAlias, entity, async));
            return ActionResult.CONTINUE;
        };
    }
}
