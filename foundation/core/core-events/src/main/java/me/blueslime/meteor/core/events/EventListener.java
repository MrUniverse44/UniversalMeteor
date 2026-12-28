package me.blueslime.meteor.core.events;

@FunctionalInterface
public interface EventListener<E extends Event> {
    void onEvent(E event) throws Exception;
}
