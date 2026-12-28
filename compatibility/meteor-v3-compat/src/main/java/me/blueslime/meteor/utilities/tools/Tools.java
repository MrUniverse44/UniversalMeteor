package me.blueslime.meteor.utilities.tools;

/** Legacy conversion names and signatures. Prefer explicit standard Java parsing for new code. */
@Deprecated
public class Tools {
    public static long toLong(String v, int fallback) {
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static int toInteger(String v, int fallback) {
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static float toFloat(String v, float fallback) {
        try {
            return Float.parseFloat(v);
        } catch (NumberFormatException | NullPointerException e) {
            return fallback;
        }
    }

    public static double toDouble(String v, float fallback) {
        try {
            return Double.parseDouble(v);
        } catch (NumberFormatException | NullPointerException e) {
            return fallback;
        }
    }

    public static byte toByte(String v, byte fallback) {
        try {
            return Byte.parseByte(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static boolean isNumber(String v) {
        return isInteger(v);
    }

    public static boolean isByte(String v) {
        try {
            Byte.parseByte(v);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static boolean isDouble(String v) {
        try {
            Double.parseDouble(v);
            return true;
        } catch (NumberFormatException | NullPointerException e) {
            return false;
        }
    }

    public static boolean isLong(String v) {
        try {
            Long.parseLong(v);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static boolean isFloat(String v) {
        try {
            Float.parseFloat(v);
            return true;
        } catch (NumberFormatException | NullPointerException e) {
            return false;
        }
    }

    public static boolean isInteger(String v) {
        try {
            Integer.parseInt(v);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
