package com.ota.flights.infrastructure.web;

import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Open SSE streams of one instance (ADR-0008). Publishing never blocks the caller (the outbox relay or a job
 * thread): each stream has a bounded queue drained by its own virtual thread, and a stream whose queue is full or
 * whose client went away is closed. Thread-safe.
 */
public class SseHub {

    private final WebProperties properties;
    private final Set<Stream> streams = ConcurrentHashMap.newKeySet();
    private final AtomicInteger open = new AtomicInteger();
    private final Supplier<SseEmitter> emitters;

    public SseHub(WebProperties properties) {
        this(properties, () -> new SseEmitter(properties.sseTimeout().toMillis()));
    }

    /** @param emitters creates the emitter of each new stream (tests pass recording or blocking emitters) */
    SseHub(WebProperties properties, Supplier<SseEmitter> emitters) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.emitters = Objects.requireNonNull(emitters, "emitters");
    }

    /**
     * Opens a stream for {@code topic} (what the client subscribed to).
     *
     * @throws ApiExceptionHandler.UnavailableException if the instance already holds {@code maxStreams} streams
     */
    public Stream open(Object topic) {
        if (open.incrementAndGet() > properties.maxStreams()) {
            open.decrementAndGet();
            throw new ApiExceptionHandler.UnavailableException("too many open event streams, retry later", null);
        }
        Stream stream = new Stream(topic, emitters.get());
        streams.add(stream);
        stream.heartbeat(); // flushes the response, so the client knows it is subscribed
        return stream;
    }

    /** Queues the event on every open stream whose topic matches. */
    public void publish(Predicate<Object> topic, String event, String id, Object data) {
        for (Stream s : streams) {
            if (topic.test(s.topic)) {
                s.send(event, id, data);
            }
        }
    }

    /** Streams whose topic matches, e.g. to re-read their jobs. */
    public List<Stream> streams(Predicate<Object> topic) {
        return streams.stream().filter(s -> topic.test(s.topic)).toList();
    }

    /** Sends the heartbeat comment to every stream. */
    public void heartbeat() {
        streams.forEach(Stream::heartbeat);
    }

    public int openStreams() {
        return open.get();
    }

    private static final Object HEARTBEAT = new Object();
    private static final Object COMPLETE = new Object();

    /** One client connection. */
    public final class Stream {

        private final Object topic;
        private final SseEmitter emitter;
        private final BlockingQueue<Object> queue = new ArrayBlockingQueue<>(properties.streamBuffer());
        private final AtomicInteger closed = new AtomicInteger();
        /** Free for the owner of the topic, e.g. the last job state sent. */
        public volatile int lastRank = -1;

        private Stream(Object topic, SseEmitter emitter) {
            this.topic = topic;
            this.emitter = emitter;
            emitter.onCompletion(this::release);
            emitter.onTimeout(this::release);
            emitter.onError(e -> release());
            Thread.ofVirtual().name("sse-stream").start(this::drain);
        }

        public SseEmitter emitter() {
            return emitter;
        }

        public Object topic() {
            return topic;
        }

        public void send(String event, String id, Object data) {
            SseEmitter.SseEventBuilder builder = SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON)
                    .reconnectTime(properties.retry().toMillis());
            if (id != null) {
                builder.id(id);
            }
            enqueue(builder);
        }

        /** Completes the stream after the events already queued. */
        public void complete() {
            enqueue(COMPLETE);
        }

        private void heartbeat() {
            enqueue(HEARTBEAT);
        }

        /** Closes the stream at once, dropping queued events; the client sees the connection end. */
        public void close() {
            if (release()) {
                Thread.ofVirtual().name("sse-close").start(emitter::complete);
            }
        }

        private void enqueue(Object item) {
            // A full buffer closes the stream. The emitter is completed on another thread: a write stuck on a slow
            // client holds the emitter's lock, and the publisher must never wait for it.
            if (closed.get() == 0 && !queue.offer(item) && release()) {
                Thread.ofVirtual().name("sse-close").start(
                        () -> emitter.completeWithError(new IOException("client too slow: event buffer full")));
            }
        }

        private void drain() {
            try {
                while (closed.get() == 0) {
                    Object item = queue.poll(1, TimeUnit.SECONDS);
                    if (item == null) {
                        continue;
                    }
                    if (item == COMPLETE) {
                        emitter.complete();
                        release();
                    } else if (item == HEARTBEAT) {
                        emitter.send(SseEmitter.event().comment("heartbeat"));
                    } else {
                        emitter.send((SseEmitter.SseEventBuilder) item);
                    }
                }
            } catch (IOException | IllegalStateException e) {
                release(); // the client went away
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                release();
            } catch (RuntimeException e) {
                // e.g. a serialization failure: the slot must not leak
                if (release()) {
                    emitter.completeWithError(e);
                }
            }
        }

        /** Frees the slot once; returns whether this call closed the stream. */
        private boolean release() {
            if (closed.compareAndSet(0, 1)) {
                streams.remove(this);
                open.decrementAndGet();
                queue.clear();
                return true;
            }
            return false;
        }
    }
}
