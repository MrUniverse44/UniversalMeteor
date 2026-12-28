package me.blueslime.meteor.commands.annotations;

import java.lang.annotation.*;
import me.blueslime.meteor.commands.api.CommandSource;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Command {
    String value();

    String namespace();

    String[] aliases() default {};

    String description() default "";

    String[] permissions() default {};

    CommandSource.Kind[] sources() default {
        CommandSource.Kind.PLAYER,
        CommandSource.Kind.CONSOLE,
        CommandSource.Kind.REMOTE,
        CommandSource.Kind.OTHER
    };

    Class<?>[] children() default {};
}
