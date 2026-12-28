package me.blueslime.meteor.container.api;

import java.lang.annotation.*;

/**
 * Explicitly requests a compiled plan even if the class has no Implement/Register members. The
 * processor also discovers already annotated legacy classes automatically. Does not register a
 * service by itself or affect runtime semantics.
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.SOURCE)
public @interface ServiceComponent {}
