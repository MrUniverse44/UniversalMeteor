package me.blueslime.meteor.storage.interfaces;

import me.blueslime.meteor.serialization.api.Codec;
import java.lang.annotation.*;

/**
 * Explicit, reusable field codec. Provider must expose an accessible no-arg constructor. The
 * generated companion instantiates it directly. Reflection creates it once per plan.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.FIELD, ElementType.RECORD_COMPONENT })
public @interface StorageAdapter {
    Class<? extends Codec<?>> value();
}
