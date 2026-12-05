package com.ota.flights.mock.api;

import com.ota.flights.mock.faults.FaultInjector;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Runtime fault control, e.g. {@code PUT /admin/faults {"errorRate":1.0}} to take a provider "down". */
@RestController
public class AdminController {

    private final FaultInjector faults;

    public AdminController(FaultInjector faults) {
        this.faults = faults;
    }

    @GetMapping("/admin/faults")
    public FaultInjector.Settings get() {
        return faults.settings();
    }

    @PutMapping("/admin/faults")
    public ResponseEntity<?> put(@RequestBody FaultInjector.Settings settings) {
        faults.update(settings);
        return ResponseEntity.ok(faults.settings());
    }
}
