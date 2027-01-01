package dev.strutwork.resilience;

import java.time.Duration;
import java.util.Map;

/** Defaults plus named overrides. */
public record ResilienceSettings(Policy defaults, Map<String, Policy> instances) {

    public ResilienceSettings {
        instances = Map.copyOf(instances);
    }

    public Policy forName(String name) {
        return instances.getOrDefault(name, defaults);
    }

    /**
     * @param timeout          limit for one attempt
     * @param maxConcurrent    calls allowed in flight
     * @param maxWait          how long a call may wait for a free place before it is refused; absorbs short bursts
     * @param failureRate      percentage of failures that opens the circuit
     * @param window           number of recent calls the rate is calculated from
     * @param openFor          how long the circuit stays open before trial calls are allowed
     * @param maxAttempts      total attempts for idempotent calls
     * @param retryDelay       delay before the second attempt; doubles each time, with jitter
     */
    public record Policy(Duration timeout, int maxConcurrent, Duration maxWait, int failureRate, int window, Duration openFor,
                         int maxAttempts, Duration retryDelay) {

        public static Policy standard() {
            return new Policy(Duration.ofSeconds(2), 50, Duration.ofMillis(250), 50, 20, Duration.ofSeconds(20), 3, Duration.ofMillis(100));
        }
    }
}
