package me.blueslime.meteor.extensions.api.annotation;

import java.lang.annotation.*;

/** Typed dependency declaration inside @MeteorExtension. */
@Target({})
@Retention(RetentionPolicy.SOURCE)
public @interface RequiresExtension {
    String id();

    String versions() default "*";

    boolean optional() default false;

    String[] imports() default {};
}
