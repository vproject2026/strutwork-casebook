package dev.strutwork.data;

import dev.strutwork.core.spi.RunJournal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.flywaydb.core.Flyway;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Keeps the journal in table {@code strutwork_run} of one of the application's databases, and idempotency keys in
 * {@code strutwork_idempotency}. A key without an expiry time belongs to a run that has not ended.
 */
public final class JdbcRunJournal implements RunJournal {

    private record Candidate(Run run, Timestamp touchedAt) {
    }

    /** Encrypts what is stored with a key. A plain hash of a request could be used to guess a card number in it. */
    public interface Seal {

        String seal(byte[] plain);

        byte[] open(String sealed);
    }

    private final Database database;
    private final Seal seal;
    private final Duration keyRetention;

    /** Does not remember idempotency keys. */
    public JdbcRunJournal(Database database) {
        this(database, null, Duration.ZERO);
    }

    /** @param keyRetention how long a finished request can be repeated with the same key */
    public JdbcRunJournal(Database database, Seal seal, Duration keyRetention) {
        this.database = database;
        this.seal = seal;
        this.keyRetention = keyRetention;
        // A separate history table keeps the framework's migrations out of the application's version sequence.
        Flyway.configure().dataSource(database.primary()).locations("classpath:db/strutworkjournal").table("strutwork_schema_history")
                .baselineOnMigrate(true).baselineVersion("0").load().migrate();
    }

    @Override
    public void started(Run run) {
        write(db -> insert(db, run));
    }

    @Override
    public void finished(String executionId) {
        write(db -> close(db, executionId));
    }

    @Override
    public boolean remembersKeys() {
        return seal != null;
    }

    @Override
    public Claim startedWithKey(Run run, Key key) {
        // The row that is in the way can disappear before it is read, when its run has just been undone.
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                write(db -> {
                    db.sql("delete from strutwork_idempotency where key_hash = ? and expires_at < ?").params(key.hash(), now()).update();
                    db.sql("insert into strutwork_idempotency (key_hash, execution_id, fingerprint) values (?, ?, ?)")
                            .params(key.hash(), run.executionId(), seal.seal(key.fingerprint().getBytes(StandardCharsets.UTF_8))).update();
                    return insert(db, run);
                });
                return new Claim(ClaimStatus.STARTED, null);
            } catch (DuplicateKeyException e) {
                Optional<Claim> existing = write(db -> db.sql("select fingerprint, response from strutwork_idempotency where key_hash = ?")
                        .param(key.hash()).query((row, n) -> existing(key, row.getString(1), row.getString(2))).optional());
                if (existing.isPresent()) {
                    return existing.get();
                }
            }
        }
        return new Claim(ClaimStatus.IN_PROGRESS, null);
    }

    private Claim existing(Key key, String fingerprint, String response) {
        if (!key.fingerprint().equals(new String(seal.open(fingerprint), StandardCharsets.UTF_8))) {
            return new Claim(ClaimStatus.DIFFERENT_REQUEST, null);
        }
        return response == null ? new Claim(ClaimStatus.IN_PROGRESS, null) : new Claim(ClaimStatus.FINISHED, seal.open(response));
    }

    @Override
    public void finishedWithKey(String executionId, byte[] response) {
        String sealed = seal.seal(response);
        write(db -> {
            close(db, executionId);
            return db.sql("update strutwork_idempotency set response = ?, expires_at = ? where execution_id = ?")
                    .params(sealed, Timestamp.from(Instant.now().plus(keyRetention)), executionId).update();
        });
    }

    @Override
    public void forgetExpiredKeys(Instant now) {
        write(db -> db.sql("delete from strutwork_idempotency where expires_at < ?").param(Timestamp.from(now)).update());
    }

    private static int insert(JdbcClient db, Run run) {
        return db.sql("""
                insert into strutwork_run (execution_id, service_id, trace_id, principal, roles, on_behalf_of, status, touched_at)
                values (?, ?, ?, ?, ?, ?, 'RUNNING', ?)""")
                .params(run.executionId(), run.serviceId(), run.traceId(), run.principal(), String.join(",", run.roles()),
                        run.onBehalfOf(), now()).update();
    }

    private static int close(JdbcClient db, String executionId) {
        int closed = db.sql("delete from strutwork_run where execution_id = ? and status = 'RUNNING'").param(executionId).update();
        if (closed == 0) {
            throw new IllegalStateException("The run was taken over by recovery");
        }
        return closed;
    }

    @Override
    public void compensated(String executionId) {
        write(db -> {
            db.sql("delete from strutwork_idempotency where execution_id = ?").param(executionId).update();
            return db.sql("delete from strutwork_run where execution_id = ?").param(executionId).update();
        });
    }

    @Override
    public List<Run> claimAbandoned(Instant touchedBefore, int limit) {
        return write(db -> {
            List<Candidate> candidates = db.sql("""
                    select execution_id, service_id, trace_id, principal, roles, on_behalf_of, touched_at from strutwork_run
                    where touched_at < ? order by touched_at limit ?""")
                    .params(Timestamp.from(touchedBefore), limit)
                    .query((row, n) -> new Candidate(new Run(row.getString(1), row.getString(2), row.getString(3), row.getString(4),
                            row.getString(5).isEmpty() ? Set.of() : Set.of(row.getString(5).split(",")), row.getString(6)), row.getTimestamp(7))).list();
            List<Run> claimed = new ArrayList<>();
            for (Candidate candidate : candidates) {
                int won = db.sql("update strutwork_run set status = 'RECOVERING', touched_at = ? where execution_id = ? and touched_at = ?")
                        .params(now(), candidate.run().executionId(), candidate.touchedAt()).update();
                if (won == 1) {
                    claimed.add(candidate.run());
                }
            }
            return claimed;
        });
    }

    private <T> T write(Function<JdbcClient, T> work) {
        return database.write(Duration.ofSeconds(5), work);
    }

    private static Timestamp now() {
        return Timestamp.from(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
    }
}
