package me.blueslime.meteor.minecraft.skins.head;

import me.blueslime.meteor.minecraft.skins.api.SkinTexture;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.io.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/**
 * Opt-in official textures.minecraft.net source. No redirects, arbitrary URLs, or third-party
 * avatar services.
 */
public final class MojangSkinImages implements SkinHeadService.ImageSource, AutoCloseable {
    private static final int MAX = 262144;
    private final Duration timeout;
    private final HttpClient client;

    public MojangSkinImages(Duration timeout) {
        this.timeout = Objects.requireNonNull(timeout);
        if (timeout.isZero()
            || timeout.isNegative()
            || timeout.compareTo(Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("Invalid image timeout");
        }
        client = HttpClient.newBuilder()
            .connectTimeout(timeout)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    }

    @Override
    public byte[] load(SkinTexture texture) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(texture.url())
            .timeout(timeout)
            .header("Accept", "image/png")
            .GET()
            .build();
        var call = client.sendAsync(request, info -> new BoundedBody());
        try {
            var response = call.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            if (response.statusCode() != 200) {
                throw new IOException("Skin image HTTP status " + response.statusCode());
            }
            return response.body();
        } catch (TimeoutException ex) {
            call.cancel(true);
            throw new java.net.SocketTimeoutException("Skin image deadline elapsed");
        } catch (InterruptedException ex) {
            call.cancel(true);
            throw ex;
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            throw new IOException("Skin image request failed", cause);
        }
    }

    /**
     * HTTP subscriber enforces the byte budget during receipt, before allocating an oversized
     * image.
     */
    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override
        public CompletionStage<byte[]> getBody() {
            return result.minimalCompletionStage();
        }

        @Override
        public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            value.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            try {
                for (var buffer : buffers) {
                    int size = buffer.remaining();
                    if (size > MAX - output.size()) {
                        throw new IOException("Skin image exceeds byte limit");
                    }
                    byte[] bytes = new byte[size];
                    buffer.get(bytes);
                    output.write(bytes);
                }
                subscription.request(1);
            } catch (Exception ex) {
                subscription.cancel();
                result.completeExceptionally(ex);
            }
        }

        @Override
        public void onError(Throwable error) {
            result.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            result.complete(output.toByteArray());
        }
    }

    /** Owns this HTTP client. Close after head-service scope retires. */
    @Override
    public void close() {
        client.shutdownNow();
        try {
            if (!client.awaitTermination(timeout)) {
                throw new IllegalStateException("Skin HTTP client retirement blocked");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted draining skin HTTP client", ex);
        }
    }
}
