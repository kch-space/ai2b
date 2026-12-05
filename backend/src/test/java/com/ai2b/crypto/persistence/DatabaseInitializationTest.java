package com.ai2b.crypto.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class DatabaseInitializationTest {
    @Test
    void initializesAnEmptyDatabaseWithTheDeploymentSql() {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:initial_schema;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new FileSystemResource("sql/init.sql")).execute(dataSource);

        var jdbc = new JdbcTemplate(dataSource);
        assertCurrentTables(jdbc);
        assertThat(jdbc.queryForList(
                "SELECT kind FROM integration_config WHERE enabled=FALSE AND version_number=0", String.class))
                .containsExactlyInAnyOrder("AI", "TELEGRAM");
        assertThat(jdbc.queryForList("SELECT ingest_id FROM market_signal_history", String.class)).isEmpty();
    }

    private static void assertCurrentTables(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables WHERE table_schema='public'
                """, String.class)).containsExactlyInAnyOrder(
                "market_provider_snapshot", "integration_config", "integration_audit", "market_signal_history", "signal_telegram_outbox");
    }
}
