package me.blueslime.meteor.storage.interfaces;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Opt-in to Meteor's compile-time accessors, constructors and builder for a mutable, top-level
 * StorageObject. No runtime behavior is attached. Requires the separately enabled storage-javac
 * plugin. IntelliJ support is provided by a separate IDE plugin. Do not combine with Lombok
 * accessor generation on the same class until coexistence is verified.
 */
@Documented
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
public @interface StorageEntity {
    boolean getters() default true;

    boolean setters() default true;

    /** Generate a public constructor taking persistent fields in declaration order. */
    boolean autoConstructor() default false;

    /** Generate an additional public zero-argument constructor, if legal. */
    boolean noArgsConstructor() default false;

    /** Generate a nested Builder and static builder() method. */
    boolean builder() default false;
}
