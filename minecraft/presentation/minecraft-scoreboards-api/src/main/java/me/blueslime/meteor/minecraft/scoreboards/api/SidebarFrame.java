package me.blueslime.meteor.minecraft.scoreboards.api;

import me.blueslime.meteor.text.api.Text;
import java.util.*;

/** Per-viewer presentation with the native sidebar's fifteen-entry limit. */
public record SidebarFrame(
    Text title,
    List<Text> lines
) {
    public SidebarFrame {
        Objects.requireNonNull(title);
        lines = List.copyOf(lines);
        if (lines.size() > 15
            || title.plain().length() > 128
            || lines.stream().anyMatch(x -> x.plain().length() > 128)) {
            throw new IllegalArgumentException("Sidebar size limit");
        }
    }
}
