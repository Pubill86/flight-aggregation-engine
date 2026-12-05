package com.ota.flights.infrastructure.provider;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** A scripted provider endpoint: each request takes the next scripted behaviour (the last one repeats). */
public final class StubProviderServer implements AutoCloseable {

    @FunctionalInterface
    public interface Behaviour {
        void respond(HttpExchange exchange) throws Exception;
    }

    private final HttpServer server;
    private final Queue<Behaviour> script = new ConcurrentLinkedQueue<>();
    private final java.util.Map<String, Behaviour> routes = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile Behaviour last = ok("text/plain", "");
    final AtomicInteger requests = new AtomicInteger();
    final CountDownLatch clientDisconnected = new CountDownLatch(1);

    public StubProviderServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            Behaviour next = routes.get(exchange.getRequestURI().getPath());
            if (next == null) {
                next = script.poll();
                if (next != null) {
                    last = next;
                } else {
                    next = last;
                }
            }
            try {
                next.respond(exchange);
            } catch (IOException e) {
                clientDisconnected.countDown();
            } catch (Exception e) {
                throw new IOException(e);
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    public StubProviderServer then(Behaviour behaviour) {
        script.add(behaviour);
        return this;
    }

    /** Always answers {@code behaviour} on {@code path}, regardless of the script. */
    public StubProviderServer route(String path, Behaviour behaviour) {
        routes.put(path, behaviour);
        return this;
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public static Behaviour ok(String contentType, String body) {
        return exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", contentType);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        };
    }

    public static Behaviour status(int code) {
        return exchange -> {
            exchange.sendResponseHeaders(code, -1);
        };
    }

    static Behaviour delay(long millis, Behaviour then) {
        return exchange -> {
            Thread.sleep(millis);
            then.respond(exchange);
        };
    }

    /** Chunked body written line by line, slowly; ends with an IOException when the client goes away. */
    static Behaviour slowStream(String contentType, String firstLine, long pauseMillis) {
        return exchange -> {
            exchange.getResponseHeaders().add("Content-Type", contentType);
            exchange.sendResponseHeaders(200, 0);
            OutputStream out = exchange.getResponseBody();
            out.write((firstLine + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            byte[] filler = ("x".repeat(8192) + "\n").getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 2_000; i++) {
                Thread.sleep(pauseMillis);
                out.write(filler);
                out.flush();
            }
        };
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
