package com.ota.flights.mock.api;

import com.ota.flights.mock.MockProperties;
import com.ota.flights.mock.faults.FaultInjector;
import com.ota.flights.mock.schedule.ProviderCatalog;
import com.ota.flights.mock.schedule.ProviderQuote;
import com.ota.flights.mock.schedule.ScheduleGenerator;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/** The three provider endpoints. Each instance only serves the providers listed in {@code mock.providers}. */
@RestController
public class ProviderController {

    private static final Pattern IATA = Pattern.compile("[A-Z]{3}");

    private final MockProperties properties;
    private final FaultInjector faults;
    private final ScheduleGenerator schedule;

    public ProviderController(MockProperties properties, FaultInjector faults) {
        this.properties = properties;
        this.faults = faults;
        this.schedule = new ScheduleGenerator(properties.dirtyRate());
    }

    @GetMapping(value = "/alpha/flights", produces = MediaType.APPLICATION_JSON_VALUE)
    public List<AlphaDtos.Offer> alpha(@RequestParam String from, @RequestParam String to, @RequestParam String date) {
        return quotes("alpha", from, to, date).stream().map(AlphaDtos::from).toList();
    }

    @GetMapping(value = "/beta/availability", produces = MediaType.APPLICATION_XML_VALUE)
    public String beta(@RequestParam String origin, @RequestParam String destination, @RequestParam String departureDate) {
        return BetaXmlWriter.write(quotes("beta", origin, destination, departureDate));
    }

    @GetMapping(value = "/gamma/search", produces = "text/csv")
    public ResponseEntity<StreamingResponseBody> gamma(@RequestParam String o, @RequestParam String d, @RequestParam String dt) {
        List<ProviderQuote> quotes = quotes("gamma", o, d, dt);
        double malformedRate = properties.malformedLineRate();
        StreamingResponseBody body = out -> {
            var writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
            writer.write(GammaCsvWriter.HEADER);
            writer.newLine();
            for (ProviderQuote q : quotes) {
                writer.write(ThreadLocalRandom.current().nextDouble() < malformedRate
                        ? GammaCsvWriter.malformed(q) : GammaCsvWriter.line(q));
                writer.newLine();
                writer.flush(); // a "string stream": lines arrive incrementally
            }
        };
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/csv")).body(body);
    }

    private List<ProviderQuote> quotes(String provider, String origin, String destination, String date) {
        if (!properties.providers().contains(provider)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, provider + " is not served by this instance");
        }
        String o = iata(origin, "origin");
        String d = iata(destination, "destination");
        LocalDate day;
        try {
            day = LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "date must be yyyy-MM-dd");
        }
        if (o.equals(d)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "origin and destination must differ");
        }
        faults.apply();
        return ProviderCatalog.quotes(provider, schedule.generate(o, d, day));
    }

    private static String iata(String raw, String field) {
        String code = raw.strip().toUpperCase(Locale.ROOT);
        if (!IATA.matcher(code).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " must be a 3-letter IATA code");
        }
        return code;
    }

    @ExceptionHandler(FaultInjector.InjectedFailure.class)
    public ResponseEntity<String> injected(FaultInjector.InjectedFailure e) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.TEXT_PLAIN).body(e.getMessage());
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<String> missing(MissingServletRequestParameterException e) {
        return ResponseEntity.badRequest().contentType(MediaType.TEXT_PLAIN).body(e.getMessage());
    }
}
