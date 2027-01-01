package dev.strutwork.data;

import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.ResilienceGuard;
import dev.strutwork.core.spi.RunJournal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DbServiceTest {

    private final DatabaseRegistry databases = new DatabaseRegistry(Map.of("main", new Database("main", new Database.Settings(
            "jdbc:h2:mem:dbtest;DB_CLOSE_DELAY=-1", null, "sa", "", 2, Duration.ofSeconds(1), "classpath:db/test"))));
    private final ExecutionContext context = ExecutionContext.of("trace-0001", Principal.ANONYMOUS, "test", Duration.ofSeconds(5));

    @AfterEach
    void close() {
        databases.close();
    }

    @Test
    void writeRollsBackWhenTheServiceRejects() {
        var insert = new CommandService<String, Integer>(
                ServiceDescriptor.of("t.insert", String.class, Integer.class).build(), databases, ResilienceGuard.none(), "main") {
            @Override
            protected Integer withDatabase(JdbcClient db, String name, ExecutionContext c) {
                int rows = db.sql("insert into item(name) values (?)").param(name).update();
                if (name.equals("bad")) {
                    throw new BusinessException("BAD", "bad");
                }
                return rows;
            }
        };
        var count = new QueryService<String, Long>(
                ServiceDescriptor.of("t.count", String.class, Long.class).build(), databases, ResilienceGuard.none(), "main") {
            @Override
            protected Long withDatabase(JdbcClient db, String request, ExecutionContext c) {
                return db.sql("select count(*) from item").query(Long.class).single();
            }
        };
        assertThat(insert.invoke("good", context)).isEqualTo(1);
        assertThatThrownBy(() -> insert.invoke("bad", context)).isInstanceOf(BusinessException.class);
        assertThat(count.invoke("", context)).isEqualTo(1);
    }

    @Test
    void journalHandsAnAbandonedRunToOneCallerAndBlocksItsLateSuccess() {
        JdbcRunJournal journal = new JdbcRunJournal(databases.get("main"));
        journal.started(new RunJournal.Run("run-1", "a.b", "trace-0001", "ann", Set.of("X", "Y"), "bob"));
        journal.started(new RunJournal.Run("run-2", "a.b", "trace-0001", "ann", Set.of(), null));
        journal.finished("run-2");
        assertThat(journal.claimAbandoned(Instant.now().minusSeconds(60), 10)).isEmpty();
        pause();
        Instant cutoff = Instant.now();
        pause();
        assertThat(journal.claimAbandoned(cutoff, 10)).singleElement()
                .satisfies(run -> assertThat(run.roles()).containsExactlyInAnyOrder("X", "Y"))
                .satisfies(run -> assertThat(run.onBehalfOf()).isEqualTo("bob"));
        assertThat(journal.claimAbandoned(cutoff, 10)).isEmpty();
        assertThatThrownBy(() -> journal.finished("run-1")).isInstanceOf(IllegalStateException.class);
        journal.compensated("run-1");
        assertThat(journal.claimAbandoned(Instant.now().plusSeconds(60), 10)).isEmpty();
    }

    @Test
    void journalRemembersKeysTogetherWithTheirRuns() {
        JdbcRunJournal journal = keyed(Duration.ofHours(1));
        RunJournal.Key key = new RunJournal.Key("hash-1", "same");
        assertThat(journal.startedWithKey(run("k-1"), key).status()).isEqualTo(RunJournal.ClaimStatus.STARTED);
        assertThat(journal.startedWithKey(run("k-2"), key).status()).isEqualTo(RunJournal.ClaimStatus.IN_PROGRESS);
        assertThat(journal.startedWithKey(run("k-2"), new RunJournal.Key("hash-1", "other")).status())
                .isEqualTo(RunJournal.ClaimStatus.DIFFERENT_REQUEST);
        journal.finishedWithKey("k-1", "answer".getBytes());
        RunJournal.Claim repeat = journal.startedWithKey(run("k-2"), key);
        assertThat(repeat.status()).isEqualTo(RunJournal.ClaimStatus.FINISHED);
        assertThat(new String(repeat.response())).isEqualTo("answer");
        // None of the refused attempts may leave a run behind, because recovery would undo it.
        assertThat(journal.claimAbandoned(Instant.now().plusSeconds(60), 10)).isEmpty();
    }

    @Test
    void anUndoneRunFreesItsKeyAndATakenOverRunCannotAnswer() {
        JdbcRunJournal journal = keyed(Duration.ofHours(1));
        RunJournal.Key key = new RunJournal.Key("hash-2", "same");
        journal.startedWithKey(run("u-1"), key);
        assertThat(journal.claimAbandoned(Instant.now().plusSeconds(60), 10)).hasSize(1);
        assertThatThrownBy(() -> journal.finishedWithKey("u-1", new byte[0])).isInstanceOf(IllegalStateException.class);
        assertThat(journal.startedWithKey(run("u-2"), key).status()).isEqualTo(RunJournal.ClaimStatus.IN_PROGRESS);
        journal.compensated("u-1");
        assertThat(journal.startedWithKey(run("u-2"), key).status()).isEqualTo(RunJournal.ClaimStatus.STARTED);
        journal.compensated("u-2");
    }

    @Test
    void keysExpireAndOnlyOneOfManyConcurrentRequestsStarts() throws Exception {
        JdbcRunJournal journal = keyed(Duration.ZERO);
        RunJournal.Key key = new RunJournal.Key("hash-3", "same");
        journal.startedWithKey(run("e-1"), key);
        journal.finishedWithKey("e-1", new byte[0]);
        pause();
        var started = new java.util.concurrent.atomic.AtomicInteger();
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var all = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 20; i++) {
                String id = "c-" + i;
                all.add(threads.submit(() -> {
                    if (journal.startedWithKey(run(id), key).status() == RunJournal.ClaimStatus.STARTED) {
                        started.incrementAndGet();
                    }
                }));
            }
            for (var one : all) {
                one.get();
            }
        }
        assertThat(started).hasValue(1);
        assertThat(journal.claimAbandoned(Instant.now().plusSeconds(60), 100)).singleElement()
                .satisfies(run -> journal.compensated(run.executionId()));
    }

    private JdbcRunJournal keyed(Duration retention) {
        return new JdbcRunJournal(databases.get("main"), new JdbcRunJournal.Seal() {
            @Override
            public String seal(byte[] plain) {
                return java.util.Base64.getEncoder().encodeToString(plain);
            }

            @Override
            public byte[] open(String sealed) {
                return java.util.Base64.getDecoder().decode(sealed);
            }
        }, retention);
    }

    private static RunJournal.Run run(String id) {
        return new RunJournal.Run(id, "a.b", "trace-0001", "ann", Set.of(), null);
    }

    private static void pause() {
        try {
            Thread.sleep(5);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void unknownDatabaseFailsAtStartup() {
        assertThatThrownBy(() -> databases.get("other")).isInstanceOf(IllegalStateException.class);
    }
}
