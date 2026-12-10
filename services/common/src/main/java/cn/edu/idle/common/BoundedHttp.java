package cn.edu.idle.common;

import java.io.IOException;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.*;

/** Bounds the full response body as well as connection/headers; cancels an unfinished exchange. */
public final class BoundedHttp {
    private BoundedHttp() {}
    public static HttpResponse<String> send(HttpClient client, HttpRequest request, Duration timeout)
            throws IOException, InterruptedException {
        var pending=client.sendAsync(request,HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            return pending.get(timeout.toMillis(),TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            throw new HttpTimeoutException("HTTP response deadline exceeded");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof IOException io) throw io;
            throw new IOException("HTTP request failed");
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }
}
