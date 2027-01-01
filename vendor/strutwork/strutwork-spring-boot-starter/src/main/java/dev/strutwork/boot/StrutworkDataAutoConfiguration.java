package dev.strutwork.boot;

import dev.strutwork.core.spi.RunJournal;
import dev.strutwork.data.Database;
import dev.strutwork.data.DatabaseRegistry;
import dev.strutwork.data.JdbcRunJournal;
import dev.strutwork.obfuscation.FieldCipher;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnClass(DatabaseRegistry.class)
public class StrutworkDataAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    DatabaseRegistry strutworkDatabaseRegistry(StrutworkProperties properties) {
        Map<String, Database> adapters = new HashMap<>();
        properties.databases().forEach((id, db) -> adapters.put(id, new Database(id, new Database.Settings(
                StrutworkOrchestrationAutoConfiguration.require(db.url(), "strutwork.databases." + id + ".url"), db.readUrl(), db.username(),
                db.password(), db.poolSize(), db.connectionTimeout(), db.migrations()))));
        return new DatabaseRegistry(adapters);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty("strutwork.orchestration.journal-database")
    RunJournal strutworkRunJournal(StrutworkProperties properties, DatabaseRegistry databases, ObjectProvider<FieldCipher> cipher) {
        // Without an encryption key, idempotency keys are refused rather than stored in a readable form.
        FieldCipher available = cipher.getIfAvailable();
        JdbcRunJournal.Seal seal = available == null ? null : new JdbcRunJournal.Seal() {
            @Override
            public String seal(byte[] plain) {
                return available.encrypt(plain, "strutwork.idempotency");
            }

            @Override
            public byte[] open(String sealed) {
                return available.decrypt(sealed, "strutwork.idempotency");
            }
        };
        return new JdbcRunJournal(databases.get(properties.orchestration().journalDatabase()), seal, properties.orchestration().keyRetention());
    }

    @Bean
    HealthIndicator strutworkDatabasesHealthIndicator(DatabaseRegistry databases) {
        return () -> {
            Health.Builder health = Health.up();
            databases.all().forEach((id, adapter) -> {
                boolean reachable = adapter.isReachable();
                health.withDetail(id, reachable ? "reachable" : "unreachable");
                if (!reachable) {
                    health.down();
                }
            });
            return health.build();
        };
    }
}
