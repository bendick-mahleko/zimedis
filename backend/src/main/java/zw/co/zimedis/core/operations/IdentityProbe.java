package zw.co.zimedis.core.operations;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty("zimedis.monitoring.identity-probe-url")
class IdentityProbe {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final HttpRequest request;
    private final AtomicInteger online = new AtomicInteger(0);
    private final MeterRegistry metrics;

    IdentityProbe(MeterRegistry metrics, @Value("${zimedis.monitoring.identity-probe-url}") String address) {
        this.metrics = metrics;
        this.request = HttpRequest.newBuilder(URI.create(address)).timeout(Duration.ofSeconds(3)).GET().build();
        metrics.gauge("zimedis.identity.available", online);
    }

    @Scheduled(fixedDelay = 30000)
    public void probe() {
        long start = System.nanoTime();
        try {
            online.set(http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200 ? 1 : 0);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            online.set(0);
        } catch (java.io.IOException ex) {
            online.set(0);
        } finally {
            metrics.timer("zimedis.identity.probe").record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
        }
    }
}
