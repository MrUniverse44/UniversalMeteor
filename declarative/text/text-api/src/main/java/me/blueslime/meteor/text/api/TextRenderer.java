package me.blueslime.meteor.text.api;

@FunctionalInterface
public interface TextRenderer<T> {
    T render(Text text);
}
