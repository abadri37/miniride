package com.miniride.server.dispatch;

import com.miniride.server.domain.DriverStatus;
import com.miniride.server.repository.DriverRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * A freshly started server has no open driver streams, so nobody can really be
 * online. Reset every driver to OFFLINE; they go AVAILABLE again when their
 * DriverSession reconnects. (With several servers you'd track presence per
 * server, e.g. in Redis with expiry, instead of resetting globally.)
 */
@Component
@Order(0)
@ConditionalOnProperty(name = "miniride.fake-drivers.enabled", havingValue = "false")
class StartupDriverReset implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StartupDriverReset.class);

    private final DriverRepository drivers;

    StartupDriverReset(DriverRepository drivers) {
        this.drivers = drivers;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        int n = drivers.setAllStatus(DriverStatus.OFFLINE);
        log.info("Startup: {} driver(s) reset to OFFLINE (no streams connected yet)", n);
    }
}
