package me.blueslime.meteor.extensions.api.annotation;

import me.blueslime.meteor.extensions.api.ReloadPolicy;
import java.lang.annotation.*;

/** Source-only declaration. Extensions-processor writes the runtime's deterministic JAR index. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.SOURCE)
public @interface MeteorExtension {
    String id();

    String version();

    String name() default "";

    String meteorVersions() default "*";

    int priority() default 0;

    String[] platforms() default {};

    String[] exports() default {};

    RequiresExtension[] dependencies() default {};

    RequiresHost[] hosts() default {};

    String[] authors() default {};

    String description() default "";

    String dataDirectory() default "";

    ReloadPolicy reload() default ReloadPolicy.RESTART_REQUIRED;
}
