package me.blueslime.meteor.storage.interfaces;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Field or parameter annotated with this identifier will be saved/loaded using a specified
 * identifier in the database.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.PARAMETER, ElementType.FIELD, ElementType.RECORD_COMPONENT })
public @interface StorageKey {

    String key() default "";

    boolean optional() default false;

    String defaultValue() default "";

    /** Opt into an exact bounded scalar index for native remote queries. */
    boolean indexed() default false;

    /** Disable automatic bounded scalar or secondary projection for this field. */
    boolean unindexed() default false;

    String[] indexedPaths() default {};

    boolean indexElements() default false;

    me.blueslime.meteor.storage.api.UniquePolicy unique() default me.blueslime.meteor.storage.api.UniquePolicy.NONE;
}
