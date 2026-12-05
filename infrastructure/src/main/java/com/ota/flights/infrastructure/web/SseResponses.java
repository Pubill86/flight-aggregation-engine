package com.ota.flights.infrastructure.web;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** SSE responses with the headers that stop proxies from caching or buffering the stream (ADR-0008). */
final class SseResponses {

    private SseResponses() {
    }

    static ResponseEntity<SseEmitter> of(SseEmitter emitter) {
        return ResponseEntity.ok().cacheControl(CacheControl.noCache()).header("X-Accel-Buffering", "no").body(emitter);
    }
}
