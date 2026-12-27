package com.softix.app_back.shared.time;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * "Now" as the wall-clock time appointments are stored in. The server runs in
 * UTC on Render, so LocalDateTime.now() there is 3h ahead of the schedule.
 */
@Component
public class BusinessClock {

    private final Clock clock;

    @Autowired
    public BusinessClock(@Value("${app.time-zone:America/Sao_Paulo}") String timeZone) {
        this(Clock.system(ZoneId.of(timeZone)));
    }

    public BusinessClock(Clock clock) {
        this.clock = clock;
    }

    public LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

}
