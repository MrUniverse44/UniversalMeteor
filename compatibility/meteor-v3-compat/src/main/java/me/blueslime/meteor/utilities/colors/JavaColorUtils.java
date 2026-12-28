package me.blueslime.meteor.utilities.colors;

import java.awt.Color;
import java.util.Locale;
import me.blueslime.meteor.utilities.tools.Tools;

/** Compatibility parser for v3 java.awt.Color forms. */
@Deprecated
public class JavaColorUtils {
    public static Color getColor(String color) {
        if (Tools.isNumber(color)) {
            return new Color(Tools.toInteger(color, 0));
        }
        if (color.contains("#")) {
            var h = color.replace("#", "");
            return switch (h.length()) {
            case 6 -> new Color(Integer.parseInt(h, 16));
            case 8 ->
                new Color(
                    Integer.parseInt(h.substring(0, 2), 16),
                    Integer.parseInt(h.substring(2, 4), 16),
                    Integer.parseInt(h.substring(4, 6), 16),
                    Integer.parseInt(h.substring(6, 8), 16)
                );
            default -> Color.WHITE;
            };
        }
        if (color.contains(",")) {
            var parts = color.replace(" ", "").split(",");
            int[] c = new int[] { 0, 0, 0, 255 };
            for (int i = 0; i < Math.min(parts.length, 4); i++) {
                c[i] = Tools.toInteger(parts[i], 0);
            }
            return new Color(c[0], c[1], c[2], c[3]);
        }
        return switch (color.toLowerCase(Locale.ENGLISH)) {
        case "white", "&r", "&f", "r", "f" -> Color.WHITE;
        case "light-gray", "light_gray", "light gray", "7", "&7" -> Color.LIGHT_GRAY;
        case "gray" -> Color.GRAY;
        case "dark-gray", "dark_gray", "dark gray", "&8", "8" -> Color.DARK_GRAY;
        case "black", "0", "&0" -> Color.BLACK;
        case "red", "&4", "4" -> Color.RED;
        case "&d", "d", "pink" -> Color.PINK;
        case "&6", "6", "orange" -> Color.ORANGE;
        case "green", "dark green", "dark-green", "dark_green", "&2", "2", "a", "&a", "lime" ->
            Color.GREEN;
        case "magenta", "&5", "5" -> Color.MAGENTA;
        case "cyan", "&b", "b" -> Color.CYAN;
        case "blue", "&1", "&9", "&3", "1", "9", "3" -> Color.BLUE;
        default -> Color.YELLOW;
        };
    }
}
