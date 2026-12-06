package com.reconcileops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.Properties;
import static org.assertj.core.api.Assertions.*;

class RecoveryDatabaseSafetyTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "jdbc:h2:file:./.data/reconcile",
        "jdbc:postgresql://example.com/reconcile_recovery_test",
        "jdbc:postgresql://localhost/real_workspace",
        "jdbc:postgresql://localhost/reconcile_recovery_test?currentSchema=public",
        "jdbc:postgresql://localhost/reconcile_recovery_test?options=-csearch_path=public",
        "jdbc:postgresql://user:password@localhost/reconcile_recovery_test",
        "jdbc:postgresql://localhost/reconcile_recovery_test#public",
        "jdbc:postgresql:reconcile_recovery_test"
    })
    void rejectsUrlsThatCouldTargetAnExistingWorkspace(String url) {
        assertThatThrownBy(() -> RecoveryProcessIT.validateRecoveryDatabaseUrl(url))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void acceptsTheDedicatedLoopbackDatabase() {
        assertThat(RecoveryProcessIT.validateRecoveryDatabaseUrl(
            "jdbc:postgresql://127.0.0.1:5432/reconcile_recovery_test").getPath())
            .isEqualTo("/reconcile_recovery_test");
    }

    @Test void defaultH2ConfigurationDoesNotDelayCommittedWrites() throws Exception {
        Properties config = new Properties();
        try (var input = getClass().getResourceAsStream("/application.properties")) {
            assertThat(input).isNotNull();
            config.load(input);
        }
        assertThat(config.getProperty("spring.datasource.url"))
            .contains("jdbc:h2:file:./.data/reconcile;").contains(";WRITE_DELAY=0}");
    }
}
