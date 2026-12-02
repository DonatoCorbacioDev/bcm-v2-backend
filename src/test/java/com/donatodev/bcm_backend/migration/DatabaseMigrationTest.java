package com.donatodev.bcm_backend.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.output.MigrateResult;
import org.mockito.MockedStatic;

/** Where the migration step takes the owner's password: the variable, else the Docker secret file. */
class DatabaseMigrationTest {

    @Test
    @DisplayName("the DB_PASSWORD variable, when set")
    void fromTheVariable() {
        assertThat(DatabaseMigration.password(Map.of("DB_PASSWORD", "from-variable"))).isEqualTo("from-variable");
    }

    @Test
    @DisplayName("otherwise the secret file, without its trailing line break")
    void fromTheSecretFile(@TempDir Path secrets) throws IOException {
        Files.writeString(secrets.resolve("DB_PASSWORD"), "from-file\n");

        assertThat(DatabaseMigration.password(Map.of("SECRETS_DIR", secrets.toString()))).isEqualTo("from-file");
        assertThat(DatabaseMigration.password(Map.of("DB_PASSWORD", "", "SECRETS_DIR", secrets.toString())))
                .isEqualTo("from-file");
    }

    @Test
    @DisplayName("neither: it refuses to start, naming what is missing")
    void neither(@TempDir Path empty) {
        Map<String, String> env = Map.of("SECRETS_DIR", empty.toString());
        assertThatThrownBy(() -> DatabaseMigration.password(env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DB_PASSWORD");
    }

    @Test
    @DisplayName("without DB_URL or DB_USERNAME it refuses to start, before touching any database")
    void requiredSettings() {
        Map<String, String> noUrl = Map.of("DB_USERNAME", "u", "DB_PASSWORD", "p");
        Map<String, String> noUsername = Map.of("DB_URL", "jdbc:mysql://x/y", "DB_PASSWORD", "p");
        assertThatThrownBy(() -> DatabaseMigration.migrate(noUrl))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("DB_URL");
        assertThatThrownBy(() -> DatabaseMigration.migrate(noUsername))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("DB_USERNAME");
        Map<String, String> blankUrl = Map.of("DB_URL", " ", "DB_USERNAME", "u", "DB_PASSWORD", "p");
        assertThatThrownBy(() -> DatabaseMigration.migrate(blankUrl))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("DB_URL");
    }

    @Test
    @DisplayName("the step prints one line with what it applied, which docker compose logs show")
    void mainPrintsTheResult() {
        MigrateResult applied = mock(MigrateResult.class);
        applied.migrationsExecuted = 2;
        applied.targetSchemaVersion = MigrationVersion.fromVersion("74").getVersion();
        MigrateResult nothing = mock(MigrateResult.class);
        PrintStream console = System.out;
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        try (MockedStatic<DatabaseMigration> step = mockStatic(DatabaseMigration.class, CALLS_REAL_METHODS)) {
            step.when(() -> DatabaseMigration.migrate(any())).thenReturn(applied, nothing);
            System.setOut(new PrintStream(printed, true, StandardCharsets.UTF_8));

            DatabaseMigration.main(new String[0]);
            DatabaseMigration.main(new String[0]);
        } finally {
            System.setOut(console);
        }

        assertThat(printed.toString(StandardCharsets.UTF_8))
                .contains("Schema migrations: 2 applied, schema at version 74")
                .contains("Schema migrations: 0 applied, schema at version unchanged");
    }

    @Test
    @DisplayName("migrates with production's settings: no baseline, every migration validated, in order")
    void migratesWithProductionSettings() {
        FluentConfiguration config = mock(FluentConfiguration.class, RETURNS_SELF);
        Flyway flyway = mock(Flyway.class);
        MigrateResult result = mock(MigrateResult.class);
        when(config.load()).thenReturn(flyway);
        when(flyway.migrate()).thenReturn(result);
        Map<String, String> env = Map.of(
                "DB_URL", "jdbc:mysql://db.example/bcm",
                "DB_USERNAME", "test-migrate-user",
                "DB_PASSWORD", "test-migrate-password");

        try (MockedStatic<Flyway> flywayStatic = mockStatic(Flyway.class)) {
            flywayStatic.when(Flyway::configure).thenReturn(config);

            assertThat(DatabaseMigration.migrate(env)).isSameAs(result);
        }

        verify(config).dataSource("jdbc:mysql://db.example/bcm", "test-migrate-user", "test-migrate-password");
        verify(config).locations(DatabaseMigration.LOCATION);
        verify(config).baselineOnMigrate(false);
        verify(config).validateOnMigrate(true);
        verify(config).outOfOrder(false);
    }

    @Test
    @DisplayName("a database it cannot reach fails the step (exit code 1), so the backend never starts on an old schema")
    void unreachableDatabaseFailsTheStep() {
        Map<String, String> env = Map.of(
                "DB_URL", "jdbc:mysql://127.0.0.1:1/bcm?connectTimeout=500",
                "DB_USERNAME", "test-migrate-user",
                "DB_PASSWORD", "test-migrate-password");

        assertThatThrownBy(() -> DatabaseMigration.migrate(env)).isInstanceOf(RuntimeException.class);
    }
}
