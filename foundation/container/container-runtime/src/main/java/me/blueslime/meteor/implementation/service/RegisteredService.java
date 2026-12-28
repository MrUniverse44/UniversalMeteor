package me.blueslime.meteor.implementation.service;

/** Service contract with optional named registration in the implementation registry. */
public interface RegisteredService extends Service {
    default String getIdentifier() {
        return "";
    }

    default boolean hasIdentifier() {
        return false;
    }
}
