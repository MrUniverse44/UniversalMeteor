package me.blueslime.meteor.examples;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

class ExamplesTest {
    @TempDir
    Path root;

    @Test
    void storage() throws Exception {
        StorageExample.main(new String[] { root.resolve("store").toString() });
    }

    @Test
    void status() throws Exception {
        MinecraftStatusExample.main(new String[0]);
    }

    @Test
    void actions() throws Exception {
        ActionPlanExample.main(new String[0]);
    }

    @Test
    void standalone() throws Exception {
        StandaloneMain.main(new String[] { root.resolve("standalone").toString(), "--smoke" });
    }

    @Test
    void configuration() throws Exception {
        ConfigurationExample.main(new String[0]);
    }
}
