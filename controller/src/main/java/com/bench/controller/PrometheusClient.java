package com.bench.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
class PrometheusClient {
    private static final int MAX_RESPONSE = 2 * 1024 * 1024;
    private final Semaphore slots = new Semaphore(4);
    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(new ProxySelector() {
                @Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
                @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
            }).build();

    PrometheusClient(ObjectMapper json) {
        this.json = StrictJson.copy(json);
    }

    JsonNode instantQuery(URI base, String query) {
        return query(base, "query", query, "");
    }

    JsonNode rangeQuery(URI base, String query, long start, long end, long step) {
        return query(base, "query_range", query, "&start=" + start + "&end=" + end + "&step=" + step);
    }

    private JsonNode query(URI base, String operation, String query, String parameters) {
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many monitoring queries");
        CompletableFuture<HttpResponse<byte[]>> pending = null;
        try {
            String prefix = base.toASCIIString();
            if (!prefix.endsWith("/")) prefix += "/";
            URI target = URI.create(prefix + "api/v1/" + operation);
            String form = "query=" + URLEncoder.encode(query, StandardCharsets.UTF_8) + parameters + "&timeout=10s";
            HttpRequest request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8)).build();
            pending = client.sendAsync(request, ignored -> new LimitedBody());
            HttpResponse<byte[]> response = pending.get(15, TimeUnit.SECONDS);
            if (response.statusCode() != 200)
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Prometheus returned HTTP " + response.statusCode());
            JsonNode document;
            try {
                document = json.readTree(response.body());
            } catch (IOException e) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid Prometheus response", e);
            }
            if (document == null || !"success".equals(document.path("status").asText())
                    || !document.path("data").isObject() || !document.path("data").path("resultType").isTextual()
                    || !document.path("data").path("result").isArray()
                    || (operation.equals("query_range") && !"matrix".equals(document.path("data").path("resultType").asText())))
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid Prometheus response");
            return document;
        } catch (TimeoutException e) {
            if (pending != null) pending.cancel(true);
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Prometheus query timed out", e);
        } catch (InterruptedException e) {
            if (pending != null) pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Prometheus query interrupted", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof HttpTimeoutException)
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Prometheus query timed out", e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Prometheus request failed or exceeded its response limit", e);
        } finally {
            slots.release();
        }
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override public CompletionStage<byte[]> getBody() { return result; }
        @Override public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            value.request(1);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                int count = buffer.remaining();
                if (count > MAX_RESPONSE - bytes.size()) {
                    subscription.cancel();
                    result.completeExceptionally(new IOException("Response exceeds limit"));
                    return;
                }
                byte[] chunk = new byte[count];
                buffer.get(chunk);
                bytes.write(chunk, 0, count);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { result.completeExceptionally(error); }
        @Override public void onComplete() { result.complete(bytes.toByteArray()); }
    }
}
