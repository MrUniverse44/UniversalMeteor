package me.blueslime.meteor.commands.annotations;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface Suggestions {
    String[] value();

    String tooltip() default "";
}
