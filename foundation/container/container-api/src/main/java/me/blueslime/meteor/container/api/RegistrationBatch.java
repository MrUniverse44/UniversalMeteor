package me.blueslime.meteor.container.api;

@FunctionalInterface
public interface RegistrationBatch extends AutoCloseable {

    @Override
    void close();
}
