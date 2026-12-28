package me.blueslime.meteor.proxy.transfer;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.minecraft.transfer.api.*;
import me.blueslime.meteor.minecraft.transfer.api.TransferService.*;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.*;
import java.util.concurrent.*;

class ProxyTransferTest {
    @Test
    void exactBackendMapping() {
        var server = new ServerId(NamespacedKey.parse("test:lobby"));
        var player = new PlayerId(UUID.randomUUID());
        var transfer = new ProxyTransfers(
            id -> id.equals(server) ? Optional.of("Lobby-1") : Optional.empty(),
            (id, name) -> {
                assertEquals(player, id);
                assertEquals("Lobby-1", name);
                return CompletableFuture.completedStage(Result.of(Status.CONNECTED));
            },
            r -> CompletableFuture.completedStage(Result.of(Status.UNSUPPORTED))
        );
        assertEquals(
            Status.CONNECTED,
            transfer.transfer(new TransferRequest(player, new TransferRequest.Backend(server)))
                .toCompletableFuture()
                .join()
                .status()
        );
        assertEquals(
            Status.UNKNOWN_SERVER,
            transfer.transfer(
                new TransferRequest(
                    player,
                    new TransferRequest.Backend(
                        new ServerId(NamespacedKey.parse("test:missing"))
                    )
                )
            )
                .toCompletableFuture()
                .join()
                .status()
        );
    }
}
