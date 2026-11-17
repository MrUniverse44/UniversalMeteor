package me.blueslime.meteor.paper.extras.actions.compiler.decorator;

import me.blueslime.meteor.paper.extras.actions.api.ActionInstruction;
import me.blueslime.meteor.paper.extras.actions.api.ActionResult;
import me.blueslime.meteor.paper.extras.actions.api.PreparedActionInstruction;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionNode;
import me.blueslime.meteor.paper.extras.actions.list.packet.PacketEntityService;
import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;
import me.blueslime.meteor.paper.extras.runtime.value.RuntimeValueCompiler;

import java.time.Duration;

/** at="..." is a nonblocking absolute offset from the first packet/timed action.
 * The original after="..." post-action delay retains its legacy semantics.
 */
public final class AtActionDecorator implements ActionInstructionDecorator {
    private final PacketEntityService schedule;
    private final RuntimeValueCompiler compiler;

    public AtActionDecorator(PacketEntityService schedule, RuntimeValueCompiler compiler) {
        this.schedule = schedule;
        this.compiler = compiler;
    }

    @Override
    public ActionInstruction decorate(ActionNode node, ActionInstruction instruction) {
        String raw = node.attribute("at");
        if (raw == null || raw.isBlank()) return instruction;
        if (schedule == null) throw new IllegalArgumentException("at= requires ActionCompiler with a timeline scheduler");
        if (node.attribute("after") != null)
            throw new IllegalArgumentException("Use either at= or after=, not both");
        RuntimeValue<Duration> offset = compiler.compileDuration(raw);
        if (instruction instanceof PreparedActionInstruction prepared) {
            // Snapshot parameters and recipients during invocation preparation.
            // The timer later does packet sending only.
            return new PreparedActionInstruction() {
                @Override public Runnable prepare(me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext context) throws Exception {
                    Duration delay = offset.resolve(context);
                    Runnable effect = prepared.prepare(context);
                    return () -> schedule.schedule(context, delay, effect);
                }
            };
        }
        return context -> {
            Duration delay = offset.resolve(context);
            // Legacy and custom instructions may depend on earlier side effects.
            // Defer their evaluation without changing their original semantics.
            schedule.schedule(context, delay, () -> {
                try {
                    instruction.execute(context);
                } catch (Exception error) {
                    throw new IllegalStateException("Timed action failed: " + node.type(), error);
                }
            });
            return ActionResult.CONTINUE;
        };
    }
}
