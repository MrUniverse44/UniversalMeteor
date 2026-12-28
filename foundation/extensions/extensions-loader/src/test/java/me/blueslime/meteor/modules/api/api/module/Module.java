package me.blueslime.meteor.modules.api.api.module;

import java.lang.annotation.*;

/**
 * Test fixture matching the legacy v3 annotation's wire shape, not production compatibility code.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.TYPE, ElementType.PACKAGE })
public @interface Module {
    String id();

    String name() default "Unknown Module";

    String version() default "0.0";

    String[] authors() default "";

    String description() default "";

    String[] dependencies() default "";

    String[] bukkitDependencies() default "";

    String folderName() default "";

    int priority() default 0;

    String platform() default "ALL";
}
