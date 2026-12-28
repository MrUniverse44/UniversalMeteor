package me.blueslime.meteor.extensions.api;

/** Modern entrypoints implement this API and expose a public no-argument constructor. */
public interface Extension {
    void start(ExtensionContext context) throws Exception;

    /** Called after successful start, when this generation admits managed work. */
    default void activated(ExtensionSession session) throws Exception {}

    /** Must tolerate partial startup. Runtime invokes before safe resource retirement. */
    default void stop(ExtensionContext context) throws Exception {}
}
