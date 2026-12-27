package com.softix.app_back.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An idle backend must leave the database idle too: Neon's free plan charges for every hour the
 * database is awake, and only suspends it after 5 minutes without activity. Does not connect to any database.
 */
class DataSourcePoolConfigTest {

    @Test
    void idlePoolReleasesEveryConnectionBeforeNeonSuspendWindow() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .run(context -> {
                    HikariDataSource pool = context.getBean(HikariDataSource.class);
                    assertThat(pool.getMinimumIdle()).isZero();
                    assertThat(pool.getKeepaliveTime()).isZero();
                    assertThat(pool.getIdleTimeout()).isPositive().isLessThan(300_000);
                });
    }
}
