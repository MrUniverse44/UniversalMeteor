package me.blueslime.meteor.storage.runtime;

import java.util.concurrent.Callable;

/** Optional activation gate for plugin-owned codecs/factories. Direct for ordinary applications. */
public interface StorageWorkGate {
    <T> T invoke(Callable<T> work) throws Exception;

    static StorageWorkGate direct() {
        return new StorageWorkGate() {
            public <T> T invoke(Callable<T> work) throws Exception {
                return work.call();
            }
        };
    }
}
