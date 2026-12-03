package ro.upt.laundry.mcp.kafka;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

@Component("readModel")
class ReadModelHealthIndicator implements HealthIndicator {

    private final ReplayProgress progress;

    ReadModelHealthIndicator(ReplayProgress progress) {
        this.progress = progress;
    }

    @Override
    public Health health() {
        return progress.isReady() ? Health.up().build() : Health.outOfService().build();
    }
}
