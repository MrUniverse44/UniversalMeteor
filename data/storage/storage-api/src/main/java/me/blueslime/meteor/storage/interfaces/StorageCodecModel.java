package me.blueslime.meteor.storage.interfaces;

import java.lang.annotation.*;

/** Opt in to a generated typed codec companion. Unlike StorageEntity this never modifies an AST. */
@Documented
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
public @interface StorageCodecModel {
    /** Stable namespace:path collection identity, independent of Java class name. */
    String collection();

    int version() default 1;
}
