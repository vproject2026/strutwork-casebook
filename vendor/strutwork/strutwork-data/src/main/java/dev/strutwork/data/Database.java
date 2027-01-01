package dev.strutwork.data;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.strutwork.core.model.ExecutionContext;
import java.time.Duration;
import java.util.function.Function;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Connection pools and transactions for one logical database, with an optional read replica. */
public final class Database implements AutoCloseable {

    /**
     * @param readUrl    replica address, or null to read from the primary
     * @param migrations Flyway location, or null when the schema is managed elsewhere
     */
    public record Settings(String url, String readUrl, String username, String password, int poolSize,
                           Duration connectionTimeout, String migrations) {

        @Override
        public String toString() {
            return "Settings[database settings hidden]";
        }
    }

    private final HikariDataSource write;
    private final HikariDataSource read;

    public Database(String id, Settings settings) {
        this.write = pool(id + "-write", settings.url(), settings, false);
        this.read = settings.readUrl() == null ? write : pool(id + "-read", settings.readUrl(), settings, true);
        if (settings.migrations() != null) {
            Flyway.configure().dataSource(write).locations(settings.migrations()).load().migrate();
        }
    }

    public <T> T read(ExecutionContext context, Function<JdbcClient, T> work) {
        return run(read, true, context.remaining(), work);
    }

    public <T> T write(ExecutionContext context, Function<JdbcClient, T> work) {
        return run(write, false, context.remaining(), work);
    }

    <T> T write(Duration limit, Function<JdbcClient, T> work) {
        return run(write, false, limit, work);
    }

    DataSource primary() {
        return write;
    }

    /** For health checks. */
    public boolean isReachable() {
        try (var connection = write.getConnection()) {
            return connection.isValid(1);
        } catch (java.sql.SQLException e) {
            return false;
        }
    }

    @Override
    public void close() {
        if (read != write) {
            read.close();
        }
        write.close();
    }

    private static <T> T run(DataSource source, boolean readOnly, Duration limit, Function<JdbcClient, T> work) {
        TransactionTemplate transaction = new TransactionTemplate(new JdbcTransactionManager(source));
        transaction.setReadOnly(readOnly);
        // Statements are cancelled at the deadline. The work stays on this thread, so the caller always learns the real outcome.
        transaction.setTimeout((int) Math.max(1, limit.toSeconds()));
        return transaction.execute(status -> work.apply(JdbcClient.create(source)));
    }

    private static HikariDataSource pool(String name, String url, Settings settings, boolean readOnly) {
        HikariConfig config = new HikariConfig();
        config.setPoolName(name);
        config.setJdbcUrl(url);
        config.setUsername(settings.username());
        config.setPassword(settings.password());
        config.setMaximumPoolSize(settings.poolSize());
        config.setConnectionTimeout(settings.connectionTimeout().toMillis());
        config.setReadOnly(readOnly);
        return new HikariDataSource(config);
    }
}
