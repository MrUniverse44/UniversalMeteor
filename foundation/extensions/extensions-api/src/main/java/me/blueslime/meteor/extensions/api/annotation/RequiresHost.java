package me.blueslime.meteor.extensions.api.annotation;

import java.lang.annotation.*;

/** Declared native host plugin/API dependency inside @MeteorExtension. */
@Target({})
@Retention(RetentionPolicy.SOURCE)
public @interface RequiresHost {
    String name();

    boolean optional() default false;

    String[] imports() default {};
}
