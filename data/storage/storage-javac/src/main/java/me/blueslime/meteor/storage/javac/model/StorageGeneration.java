package me.blueslime.meteor.storage.javac.model;

/**
 * Platform-neutral source policy shared verbatim by javac and the IDEA plugin. Java 21 syntax only.
 * this source is compiled separately into each tool, never into storage-api.
 */
public final class StorageGeneration {
    private StorageGeneration() {}

    public record Options(
        boolean getters,
        boolean setters,
        boolean autoConstructor,
        boolean noArgsConstructor,
        boolean builder
    ) {
        public static Options defaults() {
            return new Options(true, true, false, false, false);
        }

        public Options with(String key, boolean value) {
            return switch (key) {
            case "getters" ->
                new Options(value, setters, autoConstructor, noArgsConstructor, builder);
            case "setters" ->
                new Options(getters, value, autoConstructor, noArgsConstructor, builder);
            case "autoConstructor" ->
                new Options(getters, setters, value, noArgsConstructor, builder);
            case "noArgsConstructor" ->
                new Options(getters, setters, autoConstructor, value, builder);
            case "builder" ->
                new Options(getters, setters, autoConstructor, noArgsConstructor, value);
            default -> this; // javac diagnoses an unknown annotation member itself.
            };
        }
    }

    public record Field(
        String name,
        boolean booleanPrimitive,
        boolean staticField,
        boolean finalField,
        boolean initialized,
        boolean ignored,
        boolean identifier
    ) {
        public boolean persistent() {
            return !staticField && !ignored;
        }

        public boolean getter(Options options) {
            return options.getters() && !staticField;
        }

        public boolean setter(Options options) {
            return options.setters() && !staticField && !finalField && !identifier;
        }

        public boolean blankFinal() {
            return !staticField && finalField && !initialized;
        }

        public String getterName() {
            return (booleanPrimitive ? "is" : "get") + suffix();
        }

        public String setterName() {
            return "set" + suffix();
        }

        private String suffix() {
            String property = booleanPrimitive
                && name.startsWith("is")
                && name.length() > 2
                && Character.isUpperCase(name.charAt(2))
                    ? name.substring(2)
                    : name;
            return Character.toUpperCase(property.charAt(0)) + property.substring(1);
        }
    }
}
