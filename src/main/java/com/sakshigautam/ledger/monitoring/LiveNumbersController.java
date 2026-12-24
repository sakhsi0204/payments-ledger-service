package com.sakshigautam.ledger.monitoring;

import io.swagger.v3.oas.annotations.Hidden;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Feeds the charts on the front page. Not part of the API: it needs no key, so that watching doesn't
 * use up anyone's rate limit, and it only has totals, never an account or a client.
 */
@RestController
@Hidden
@ConditionalOnProperty("ledger.public-metrics")
class LiveNumbersController {

    record Live(int stepSeconds, String grafanaUrl, LiveNumbers.Now now, List<LiveNumbers.Point> points) {
    }

    private final LiveNumbers numbers;
    private final String grafanaUrl;

    LiveNumbersController(LiveNumbers numbers, @Value("${ledger.grafana-url}") String grafanaUrl) {
        this.numbers = numbers;
        this.grafanaUrl = grafanaUrl;
    }

    /** Only the points after the given time, so that a page that is already open asks for little. */
    @GetMapping("/console/metrics")
    Live live(@RequestParam(defaultValue = "0") long after) {
        return new Live(LiveNumbers.STEP_SECONDS, grafanaUrl, numbers.now(), numbers.after(after));
    }
}
