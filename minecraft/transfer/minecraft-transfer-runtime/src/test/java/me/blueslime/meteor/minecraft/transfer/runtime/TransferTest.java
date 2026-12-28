package me.blueslime.meteor.minecraft.transfer.runtime;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.minecraft.transfer.api.*;
import me.blueslime.meteor.minecraft.transfer.api.TransferService.*;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.*;
import java.time.*;
import java.util.concurrent.*;

class TransferTest {
    TransferRequest request() {
        return new TransferRequest(
            new PlayerId(UUID.randomUUID()),
            new TransferRequest.Backend(new ServerId(NamespacedKey.parse("test:lobby")))
        );
    }

    @Test
    void singleFlightAndCapacity() throws Exception {
        var nativeResult = new CompletableFuture<Result>();
        try (var runtime = new TransferRuntime(r -> nativeResult, 1, Duration.ofSeconds(1))) {
            var request = request();
            var first = runtime.transfer(request);
            assertEquals(
                Status.BUSY,
                runtime.transfer(request).toCompletableFuture().get().status()
            );
            assertEquals(
                Status.BUSY,
                runtime.transfer(request()).toCompletableFuture().get().status()
            );
            nativeResult.complete(Result.of(Status.CONNECTED));
            assertEquals(Status.CONNECTED, first.toCompletableFuture().get().status());
            assertEquals(0, runtime.outstanding());
        }
    }

    @Test
    void closeDoesNotPretendNativeCompletion() {
        var nativeResult = new CompletableFuture<Result>();
        var runtime = new TransferRuntime(r -> nativeResult, 1, Duration.ofMillis(5));
        var result = runtime.transfer(request());
        assertThrows(IllegalStateException.class, runtime::close);
        assertFalse(result.toCompletableFuture().isDone());
        nativeResult.complete(Result.of(Status.REQUESTED));
        runtime.close();
        assertEquals(
            Status.BUSY,
            runtime.transfer(request()).toCompletableFuture().join().status()
        );
    }

    @Test
    void nativeFailureIsNotSuccess() {
        try (var runtime = new TransferRuntime(
            r -> CompletableFuture.failedFuture(new IllegalStateException()),
            1,
            Duration.ofSeconds(1)
        )) {
            assertEquals(
                Status.FAILED,
                runtime.transfer(request()).toCompletableFuture().join().status()
            );
        }
    }
}
