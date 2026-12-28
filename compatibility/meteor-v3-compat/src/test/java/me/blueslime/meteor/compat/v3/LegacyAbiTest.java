package me.blueslime.meteor.compat.v3;

import java.io.*;
import java.lang.invoke.MethodType;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyAbiTest {
    private static final String BASELINE = "/baseline/v3-public-protected.tsv";

    private static boolean visible(Member member, String access) {
        return Modifier.isPublic(member.getModifiers())
            || access.equals("protected") && Modifier.isProtected(member.getModifiers());
    }

    private static boolean staticness(Member member, String expected) {
        return Modifier.isStatic(member.getModifiers()) == expected.equals("static");
    }

    private static String descriptor(Method m) {
        return MethodType.methodType(m.getReturnType(), m.getParameterTypes()).descriptorString();
    }

    private static String descriptor(Constructor<?> c) {
        return MethodType.methodType(void.class, c.getParameterTypes()).descriptorString();
    }

    private static boolean method(
        Class<?> type,
        String name,
        String desc,
        String access,
        String staticness
    ) {
        if (type == null) {
            return false;
        }
        if (name.equals("<init>")) {
            return Arrays.stream(type.getDeclaredConstructors())
                .anyMatch(c -> descriptor(c).equals(desc) && visible(c, access));
        }
        if (Arrays.stream(type.getDeclaredMethods())
            .anyMatch(
                m -> m.getName().equals(name)
                    && descriptor(m).equals(desc)
                    && visible(m, access)
                    && staticness(m, staticness)
            )) {
            return true;
        }
        if (method(type.getSuperclass(), name, desc, access, staticness)) {
            return true;
        }
        return Arrays.stream(type.getInterfaces())
            .anyMatch(i -> method(i, name, desc, access, staticness));
    }

    private static boolean field(
        Class<?> type,
        String name,
        String desc,
        String access,
        String staticness
    ) {
        if (type == null) {
            return false;
        }
        if (Arrays.stream(type.getDeclaredFields())
            .anyMatch(
                f -> f.getName().equals(name)
                    && f.getType().descriptorString().equals(desc)
                    && visible(f, access)
                    && staticness(f, staticness)
            )) {
            return true;
        }
        if (field(type.getSuperclass(), name, desc, access, staticness)) {
            return true;
        }
        return Arrays.stream(type.getInterfaces())
            .anyMatch(i -> field(i, name, desc, access, staticness));
    }

    @Test
    void originalCompiledPublicProtectedDescriptorsHaveSingleOwners() throws Exception {
        var loader = getClass().getClassLoader();
        var failures = new ArrayList<String>();
        int classes = 0, members = 0;
        try (var reader = new BufferedReader(
            new InputStreamReader(
                Objects.requireNonNull(getClass().getResourceAsStream(BASELINE)),
                StandardCharsets.UTF_8
            )
        )) {
            reader.readLine();
            for (String line; (line = reader.readLine()) != null;) {
                String[] r = line.split("\t", -1);
                assertEquals(6, r.length, line);
                Class<?> c = Class.forName(r[0], false, loader);
                switch (r[1]) {
                case "type" -> {
                    classes++;
                    var resources = Collections.list(
                        loader.getResources(r[0].replace('.', '/') + ".class")
                    );
                    if (resources.size() != 1 || !Modifier.isPublic(c.getModifiers())) {
                        failures.add("Type ownership/access: " + r[0] + " " + resources);
                    }
                }
                case "method" -> {
                    members++;
                    if (!method(c, r[2], r[3], r[4], r[5])) {
                        failures.add(line);
                    }
                }
                case "field" -> {
                    members++;
                    if (!field(c, r[2], r[3], r[4], r[5])) {
                        failures.add(line);
                    }
                }
                default -> fail("Unknown baseline member " + line);
                }
            }
        }
        assertEquals(37, classes);
        assertEquals(224, members);
        assertTrue(failures.isEmpty(), () -> "Legacy ABI gaps:\n" + String.join("\n", failures));
    }

    @Test
    void retainedStorageAnnotationDefaultsAndRuntimeRetention() throws Exception {
        var key = me.blueslime.meteor.storage.interfaces.StorageKey.class;
        assertEquals("", key.getMethod("key").getDefaultValue());
        assertEquals(false, key.getMethod("optional").getDefaultValue());
        assertEquals("", key.getMethod("defaultValue").getDefaultValue());
        for (var annotation : List.of(
            key,
            me.blueslime.meteor.storage.interfaces.StorageIdentifier.class,
            me.blueslime.meteor.storage.interfaces.StorageConstructor.class,
            me.blueslime.meteor.storage.interfaces.StorageIgnore.class,
            me.blueslime.meteor.storage.interfaces.StorageExtraIdentifier.class
        )) {
            assertEquals(
                java.lang.annotation.RetentionPolicy.RUNTIME,
                annotation.getAnnotation(java.lang.annotation.Retention.class).value()
            );
        }
    }

    @Test
    void originalSourceConsumerRuns() {
        LegacySourceConsumer.main(new String[0]);
    }
}
