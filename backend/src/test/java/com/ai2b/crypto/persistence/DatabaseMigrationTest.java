package com.ai2b.crypto.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class DatabaseMigrationTest {
    @Test
    void upgradesV6WithoutRemovingProviderDataOrIntegrationConfiguration() {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:retired_binance_v7;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var locations = new String[] {"classpath:db/migration", "classpath:db/vendor/h2", "classpath:db/application"};
        Flyway.configure().dataSource(dataSource).locations(locations).target("6").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO market_provider_snapshot(feed, collected_at, payload) VALUES ('coins', CURRENT_TIMESTAMP, '[]')");
        jdbc.update("UPDATE integration_config SET version_number=3 WHERE kind='TELEGRAM'");

        var flyway = Flyway.configure().dataSource(dataSource).locations(locations).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(2);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("8");
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables WHERE table_schema='public'
                """, String.class)).containsExactlyInAnyOrder(
                "flyway_schema_history", "market_provider_snapshot", "integration_config", "integration_audit", "market_signal_history");
        assertThat(jdbc.queryForObject("SELECT payload FROM market_provider_snapshot WHERE feed='coins'", String.class)).isEqualTo("[]");
        assertThat(jdbc.queryForObject("SELECT version_number FROM integration_config WHERE kind='TELEGRAM'", Long.class)).isEqualTo(3L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM integration_config WHERE kind='AI'", Integer.class)).isEqualTo(1);
    }
}
