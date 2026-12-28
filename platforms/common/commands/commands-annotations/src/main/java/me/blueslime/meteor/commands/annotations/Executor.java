package me.blueslime.meteor.commands.annotations;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Executor {
    /** SOURCE is the safe default: player owner or proxy async lane. */
    Lane value() default Lane.SOURCE;

    enum Lane {
        SOURCE,
        CALLER,
        ASYNC,
        GLOBAL
    }
}
