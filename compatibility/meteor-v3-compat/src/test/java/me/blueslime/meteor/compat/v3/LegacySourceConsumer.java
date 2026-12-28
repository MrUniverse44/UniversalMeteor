package me.blueslime.meteor.compat.v3;

import me.blueslime.meteor.implementation.Implements;
import me.blueslime.meteor.implementation.registration.RegistrationData;
import me.blueslime.meteor.color.UniversalColorParser;
import me.blueslime.meteor.color.renders.*;
import me.blueslime.meteor.utilities.tools.Tools;
import me.blueslime.meteor.utilities.text.TextReplacer;
import me.blueslime.meteor.utilities.consumer.PluginConsumer;
import me.blueslime.meteor.storage.interfaces.*;
import java.util.*;

/**
 * This source is compiled against unmodified v3 classes and linked against v4 in binary smoke
 * verification.
 */
public final class LegacySourceConsumer {
    private static void check(boolean ok) {
        if (!ok) {
            throw new AssertionError("Legacy source fixture failed");
        }
    }

    public static final class OldModel implements StorageObject {
        @StorageIdentifier
        public final String id;

        @StorageKey(key = "count", optional = true, defaultValue = "0")
        public final int count;

        @StorageExtraIdentifier
        public final String alias;
        @StorageIgnore
        public String ignored;

        @StorageConstructor
        public OldModel(
            @StorageIdentifier String id,
            @StorageKey(key = "count") int count,
            @StorageKey(key = "alias") String alias
        ) {
            this.id = id;
            this.count = count;
            this.alias = alias;
        }
    }

    public static void main(String[] args) {
        String key = "compat-fixture-source";
        Implements.setEntry(String.class, key, "registered");
        try {
            check("registered".equals(Implements.fetch(String.class, key)));
        } finally {
            Implements.unregister(RegistrationData.fromData(String.class, key));
        }
        check(Tools.toInteger("42", 0) == 42);
        check(TextReplacer.builder().replace("%name%", "Alex").apply("%name%").equals("Alex"));
        check(PluginConsumer.ofUnchecked(() -> "ok").equals("ok"));
        var colors = UniversalColorParser.parse("&ahello &lworld");
        check(colors.getFirst().color.toHex().equals("#55ff55"));
        check(colors.getLast().bold);
        check(UniversalColorParser.stripColor("&ahello").equals("hello"));
        check(StringRenderer.translate("&ahello").endsWith("hello"));
        check(ComponentRenderer.translateList(List.of("&ahello")).size() == 1);
        check(BungeeRenderer.translateAsSingle("hello").toPlainText().equals("hello"));
        check(OldModel.class.getDeclaredFields().length == 4);
        System.out.println("Legacy source/linked consumer OK");
    }
}
