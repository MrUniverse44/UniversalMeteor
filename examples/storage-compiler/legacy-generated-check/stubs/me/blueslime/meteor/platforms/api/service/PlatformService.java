package me.blueslime.meteor.platforms.api.service;

public interface PlatformService {

    default StubLogger getLogger() {
        return new StubLogger();
    }

    public final class StubLogger {

        public void error(String message) {
            throw new AssertionError(message);
        }

        public void error(Exception cause, String message) {
            throw new AssertionError(message, cause);
        }
    }
}
