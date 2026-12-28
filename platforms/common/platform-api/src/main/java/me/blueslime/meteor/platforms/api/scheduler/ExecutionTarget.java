package me.blueslime.meteor.platforms.api.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;
import java.util.UUID;

/** Explicit affinity. Region coordinates are CHUNK coordinates, not block coordinates. */
public sealed interface ExecutionTarget
    permits ExecutionTarget.Global,
    ExecutionTarget.Region,
    ExecutionTarget.Entity,
    ExecutionTarget.Async {
    enum Kind {
        GLOBAL,
        REGION,
        ENTITY,
        ASYNC
    }

    Kind kind();

    record Global() implements ExecutionTarget {
        @Override
        public Kind kind() {
            return Kind.GLOBAL;
        }
    }

    record Region(
        NamespacedKey world,
        int chunkX,
        int chunkZ
    ) implements ExecutionTarget {
        public Region {
            Objects.requireNonNull(world);
        }

        @Override
        public Kind kind() {
            return Kind.REGION;
        }

        public static Region fromBlock(NamespacedKey world, int blockX, int blockZ) {
            return new Region(world, Math.floorDiv(blockX, 16), Math.floorDiv(blockZ, 16));
        }
    }

    record Entity(
        UUID id
    ) implements ExecutionTarget {
        public Entity {
            Objects.requireNonNull(id);
        }

        @Override
        public Kind kind() {
            return Kind.ENTITY;
        }
    }

    record Async() implements ExecutionTarget {
        @Override
        public Kind kind() {
            return Kind.ASYNC;
        }
    }

    static Global global() {
        return new Global();
    }

    static Async async() {
        return new Async();
    }

    static Entity entity(UUID id) {
        return new Entity(id);
    }
}
