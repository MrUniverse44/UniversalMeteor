package me.blueslime.meteor.bukkit.packetevents.scoreboards;

import java.util.*;

/** Detached display-slot state, scoped to a single packet connection. */
final class SidebarOwnership {
    private String own, foreign;
    private boolean showing;

    void foreignDisplay(String objective) {
        if (Objects.equals(own, objective) && own != null) {
            showing = true;
            return;
        }
        foreign = objective == null || objective.isBlank() ? null : objective;
        showing = false;
    }

    void foreignRemove(String objective) {
        if (Objects.equals(foreign, objective)) {
            foreign = null;
        }
        if (Objects.equals(own, objective)) {
            showing = false;
        }
    }

    boolean claim(String objective) {
        Objects.requireNonNull(objective);
        boolean needed = !showing || !objective.equals(own);
        own = objective;
        showing = true;
        return needed;
    }

    Optional<String> release(String objective) {
        if (!Objects.equals(own, objective)) {
            return Optional.empty();
        }
        var restore = showing ? Optional.ofNullable(foreign) : Optional.<String>empty();
        own = null;
        showing = false;
        return restore;
    }
}
