package me.blueslime.meteor.utilities.executable;

@Deprecated
@FunctionalInterface
public interface PluginExecutable<T> {
    void execute(T value);
}
