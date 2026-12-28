package me.blueslime.meteor.commands.annotations;

import java.util.List;

/** Instance-based children for constructor-injected services. Annotate children with Subcommand. */
public interface CommandGroup {
    List<?> children();
}
