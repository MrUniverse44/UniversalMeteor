package me.blueslime.meteor.compute.ffm;

import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class NativeSelectionTest {
    @Test
    void missingBinaryDoesNotBreakJavaSelection() {
        var load = RustTerrainComputer.tryLoad(
            Path.of("missing-meteor-compute-binary"),
            "0".repeat(64)
        );
        assertTrue(load.engine().isEmpty());
        assertFalse(load.detail().isBlank());
    }

    @Test
    void invalidDigestNeverEnablesNative() {
        assertTrue(RustTerrainComputer.tryLoad(Path.of("."), "invalid").engine().isEmpty());
    }
}
