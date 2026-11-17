package me.blueslime.meteor.paper.extras.actions.list;

import me.blueslime.meteor.paper.extras.actions.api.Action;
import me.blueslime.meteor.paper.extras.actions.api.ActionInstruction;
import me.blueslime.meteor.paper.extras.actions.api.ActionResult;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionCompileContext;
import me.blueslime.meteor.paper.extras.actions.compiler.ActionNode;
import me.blueslime.meteor.paper.extras.runtime.context.ContextKey;
import me.blueslime.meteor.paper.extras.runtime.context.ContextKeys;
import me.blueslime.meteor.paper.extras.actions.exception.ActionCompileException;
import me.blueslime.meteor.paper.extras.actions.exception.ActionExecutionException;
import me.blueslime.meteor.paper.extras.runtime.text.ExecutionTextResolver;

import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class PlaySoundAction
        implements Action {

    private final Map<String, Sound> soundCache =
            new ConcurrentHashMap<>();

    private final Set<String> missingSounds =
            ConcurrentHashMap.newKeySet();

    private final ExecutionTextResolver textResolver;

    public PlaySoundAction(
            ExecutionTextResolver textResolver
    ) {
        this.textResolver = textResolver;
    }

    @Override
    public String id() {
        return "sound";
    }

    @Override
    public Set<ContextKey<?>> requirements(
            ActionNode node
    ) {
        return Set.of(
                ContextKeys.PLAYER_ID
        );
    }

    @Override
    public ActionInstruction compile(ActionNode node, ActionCompileContext compile) {
        SoundSpec spec = parseSpec(node);
        // Parse every numeric parameter exactly once; constant values are
        // reduced at compilation, dynamic PAPI values are resolved per dispatch.
        var compiledVolume = compile.values().compileDouble(spec.volume());
        var compiledPitch = compile.values().compileDouble(spec.pitch());
        boolean dynamicName = isDynamic(spec.name());
        Sound fixedSound = dynamicName ? null : requireSound(spec.name());
        var name = dynamicName ? compile.values().compileString(spec.name()) : null;
        return new me.blueslime.meteor.paper.extras.actions.api.PreparedActionInstruction() {
            @Override
            public Runnable prepare(me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext context) throws Exception {
                double volumeValue = compiledVolume.resolve(context);
                double pitchValue = compiledPitch.resolve(context);
                if (!Double.isFinite(volumeValue) || volumeValue < 0 || volumeValue > 16
                        || !Double.isFinite(pitchValue) || pitchValue < 0 || pitchValue > 2) {
                    throw new IllegalArgumentException("Sound volume (0..16) or pitch (0..2) outside limits");
                }
                float volume = (float) volumeValue;
                float pitch = (float) pitchValue;
                String soundName = name == null ? null :
                        textResolver.resolveContext(context, name.resolve(context));
                return () -> context.syncPlayer(player -> {
                    Sound resolved = fixedSound == null
                            ? resolveSound(textResolver.resolvePlaceholders(player, soundName)) : fixedSound;
                    if (resolved == null)
                        throw new ActionExecutionException("Unknown sound: " + soundName);
                    player.playSound(player.getLocation(), resolved, volume, pitch);
                });
            }
        };
    }

    private SoundSpec parseSpec(
            ActionNode node
    ) {
        String name =
                firstNonBlank(
                        node.attribute("name"),
                        node.attribute("sound")
                );

        String volume =
                node.attribute(
                        "volume",
                        "1"
                );

        String pitch =
                node.attribute(
                        "pitch",
                        "1"
                );

        /*
         * Modern attributes take priority.
         */
        if (name != null) {
            return new SoundSpec(
                    name,
                    volume,
                    pitch
            );
        }

        /*
         * Legacy:
         *
         * <sound>ENTITY_PLAYER_LEVELUP,1,1
         */
        String payload =
                node.payload().trim();

        if (payload.isEmpty()) {
            throw new ActionCompileException(
                    "Sound action requires a sound name"
            );
        }

        String[] split =
                payload.split(",", 3);

        name =
                split[0].trim();

        if (split.length >= 2) {
            volume =
                    split[1].trim();
        }

        if (split.length >= 3) {
            pitch =
                    split[2].trim();
        }

        return new SoundSpec(
                name,
                volume,
                pitch
        );
    }

    private Sound requireSound(
            String input
    ) {
        Sound sound =
                resolveSound(input);

        if (sound == null) {
            throw new ActionCompileException(
                    "Sound '"
                            + input
                            + "' does not exist"
            );
        }

        return sound;
    }

    private Sound resolveSound(
            String input
    ) {
        if (input == null || input.isBlank()) {
            return null;
        }

        String normalized =
                input.trim()
                        .toLowerCase(
                                Locale.ROOT
                        );

        Sound cached =
                soundCache.get(normalized);

        if (cached != null) {
            return cached;
        }

        /*
         * Modern namespaced key:
         *
         * minecraft:entity.player.levelup
         *
         * or:
         *
         * entity.player.levelup
         */
        String directInput =
                normalized.contains(":")
                        ? normalized
                        : "minecraft:"
                          + normalized;

        NamespacedKey directKey =
                NamespacedKey.fromString(
                        directInput
                );

        if (directKey != null) {
            Sound direct =
                    Registry.SOUND_EVENT.get(
                            directKey
                    );

            if (direct != null) {
                soundCache.put(
                        normalized,
                        direct
                );

                return direct;
            }
        }

        /*
         * Backwards compatibility:
         *
         * ENTITY_PLAYER_LEVELUP
         *
         * maps to:
         *
         * minecraft:entity.player.levelup
         */
        String legacy = input.trim().toUpperCase(Locale.ROOT);

        for (Sound sound :
                Registry.SOUND_EVENT) {

            NamespacedKey key =
                    Registry.SOUND_EVENT
                            .getKey(sound);

            if (key == null) {
                continue;
            }

            String legacyKey =
                    key.getKey()
                            .replace(
                                    '.',
                                    '_'
                            )
                            .toUpperCase(
                                    Locale.ROOT
                            );

            if (
                    legacyKey.equals(legacy) ||
                            (
                                    key.getNamespace()
                                            .equalsIgnoreCase(
                                                    "minecraft"
                                            ) &&
                                            (
                                                    "MINECRAFT:"
                                                            + legacyKey
                                            ).equals(legacy)
                            )
            ) {
                soundCache.put(
                        normalized,
                        sound
                );

                return sound;
            }
        }

        missingSounds.add(normalized);

        return null;
    }

    private float parseFloat(
            String input,
            String field
    ) {
        try {
            return Float.parseFloat(
                    input
            );

        } catch (
                NumberFormatException exception
        ) {
            throw new ActionCompileException(
                    "Invalid sound "
                            + field
                            + " '"
                            + input
                            + "'",
                    exception
            );
        }
    }

    private float parseRuntimeFloat(
            String input,
            String field
    ) {
        try {
            return Float.parseFloat(
                    input
            );

        } catch (
                NumberFormatException exception
        ) {
            throw new ActionExecutionException(
                    "Invalid dynamic sound "
                            + field
                            + " '"
                            + input
                            + "'",
                    exception
            );
        }
    }

    private boolean isDynamic(
            String input
    ) {
        if (input == null) {
            return false;
        }

        return input.contains("<") ||
                input.contains("%") ||
                input.contains("{");
    }

    private String firstNonBlank(String first, String second) {
        if (
                first != null &&
                        !first.isBlank()
        ) {
            return first;
        }

        if (second != null && !second.isBlank()) {
            return second;
        }

        return null;
    }

    private record SoundSpec(
            String name,
            String volume,
            String pitch
    ) {}
}