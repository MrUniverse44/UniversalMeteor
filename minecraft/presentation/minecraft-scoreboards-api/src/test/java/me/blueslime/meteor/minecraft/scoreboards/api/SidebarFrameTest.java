package me.blueslime.meteor.minecraft.scoreboards.api;

import me.blueslime.meteor.minecraft.scoreboards.api.SidebarFrame;

import me.blueslime.meteor.text.api.Text;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SidebarFrameTest {
    @Test
    void supportsDuplicateVisibleTextButLimitsEntries() {
        var line = Text.plain("same");
        assertEquals(
            15,
            new SidebarFrame(Text.plain("title"), Collections.nCopies(15, line))
                .lines()
                .size()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new SidebarFrame(Text.plain("title"), Collections.nCopies(16, line))
        );
    }
}
