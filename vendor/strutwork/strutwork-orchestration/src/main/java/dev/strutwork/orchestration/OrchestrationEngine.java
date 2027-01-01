package dev.strutwork.orchestration;

import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.error.StrutworkException;
import dev.strutwork.core.error.StrutworkExceptions;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.logging.TraceScope;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.spi.RunJournal;
import dev.strutwork.orchestration.Orchestration.Call;
import dev.strutwork.orchestration.Orchestration.Chain;
import dev.strutwork.orchestration.Orchestration.Compensation;
import dev.strutwork.orchestration.Orchestration.Node;
import dev.strutwork.orchestration.Orchestration.Parallel;
import dev.strutwork.orchestration.ProtocolInvoker.Invocation;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs orchestrations. When a required step fails, completed steps are compensated in reverse order,
 * together with any step whose outcome is unknown because it failed with a system error.
 * With a {@link RunJournal}, runs that crashed or could not be fully compensated are compensated again by {@link #recover}.
 * Without one, compensation is best effort.
 */
public final class OrchestrationEngine implements AutoCloseable {

    private final Map<String, Orchestration> definitions;
    private final Map<String, ProtocolInvoker> invokers;
    private final JsonMapper mapper;
    private final StructuredLogger log;
    private final Duration compensationBudget;
    private final RunJournal journal;
    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("strutwork-branch-", 0).factory());

    /** @param journal null to keep runs in memory only */
    public OrchestrationEngine(Collection<Orchestration> definitions, Collection<ProtocolInvoker> invokers, JsonMapper mapper,
                               StructuredLogger log, Duration compensationBudget, RunJournal journal) {
        this.definitions = definitions.stream().collect(Collectors.toUnmodifiableMap(Orchestration::serviceId, Function.identity()));
        this.invokers = invokers.stream().collect(Collectors.toUnmodifiableMap(ProtocolInvoker::protocol, Function.identity()));
        this.mapper = mapper;
        this.log = log;
        this.compensationBudget = compensationBudget;
        this.journal = journal;
    }

    JsonMapper mapper() {
        return mapper;
    }

    /** Checks every definition against the running configuration. */
    public void verify(Collection<String> orchestratedServices) {
        for (String service : orchestratedServices) {
            if (!definitions.containsKey(service)) {
                throw new IllegalStateException("No orchestration file for service " + service);
            }
        }
        definitions.values().forEach(definition -> verify(definition.serviceId(), definition.steps()));
    }

    private void verify(String serviceId, Node node) {
        switch (node) {
            case Chain chain -> chain.nodes().forEach(child -> verify(serviceId, child));
            case Parallel parallel -> parallel.nodes().forEach(child -> verify(serviceId, child));
            case Call call -> {
                try {
                    ProtocolInvoker invoker = invoker(call);
                    invoker.verify(new Invocation(call.service(), call.target(), call.key(), call.idempotent(), null));
                    if (call.compensation() != null) {
                        requireRecoverable(call.compensation());
                        invoker.verify(new Invocation(call.compensation().service(), call.target(), call.key(), true, null));
                    }
                } catch (IllegalStateException e) {
                    throw new IllegalStateException("Orchestration " + serviceId + ", step " + call.id() + ": " + e.getMessage(), e);
                }
            }
        }
    }

    /** After a crash only the context is known, so a journaled compensation must not need anything else. */
    private void requireRecoverable(Compensation compensation) {
        if (journal != null && compensation.mappings().stream().anyMatch(m -> m.from() != null && !m.from().startsWith("context."))) {
            throw new IllegalStateException("with a journal, compensation may only map from context.*");
        }
    }

    public JsonNode run(String serviceId, JsonNode request, ExecutionContext context) {
        Orchestration definition = definitions.get(serviceId);
        OrchestrationState state = new OrchestrationState(mapper, request, UUID.randomUUID().toString(), context);
        ConcurrentLinkedDeque<Call> undo = new ConcurrentLinkedDeque<>();
        boolean journaled = journal != null && !compensable(definition.steps()).isEmpty();
        boolean keyed = context.idempotencyKey() != null;
        if (keyed && !acceptsIdempotencyKey(serviceId)) {
            throw new IllegalStateException("No journal can remember the idempotency key");
        }
        if (journaled) {
            RunJournal.Run run = new RunJournal.Run(state.executionId(), serviceId, context.traceId(), context.principal().id(),
                    context.principal().roles(), context.onBehalfOf());
            if (keyed) {
                RunJournal.Claim claim = journal.startedWithKey(run, key(serviceId, request, context));
                switch (claim.status()) {
                    case STARTED -> { }
                    case FINISHED -> {
                        log.info("orchestration.replayed", "service", serviceId);
                        return mapper.readTree(claim.response());
                    }
                    case IN_PROGRESS -> throw new BusinessException("REQUEST_IN_PROGRESS",
                            "The first request with this idempotency key has not ended yet; try again shortly");
                    case DIFFERENT_REQUEST -> throw new BusinessException("IDEMPOTENCY_KEY_REUSED",
                            "This idempotency key was used for a different request");
                }
            } else {
                journal.started(run);
            }
        }
        try {
            run(definition.steps(), state, undo, context);
            JsonNode response = state.build(definition.response());
            if (journaled) {
                // Before the caller hears of success. If this fails, the run is undone and reported as failed.
                if (keyed) {
                    journal.finishedWithKey(state.executionId(), mapper.writeValueAsBytes(response));
                } else {
                    journal.finished(state.executionId());
                }
            }
            return response;
        } catch (RuntimeException e) {
            boolean clean = compensate(serviceId, undo, state, context.withBudget(compensationBudget));
            if (journaled && clean) {
                close(state.executionId());
            }
            throw e;
        }
    }

    /**
     * Compensates runs that were abandoned before {@code touchedBefore}. All compensations of the orchestration run,
     * because it is unknown which steps took effect. Runs that still cannot be compensated are retried later.
     */
    public int recover(Instant touchedBefore) {
        if (journal == null) {
            return 0;
        }
        journal.forgetExpiredKeys(Instant.now());
        List<RunJournal.Run> abandoned = journal.claimAbandoned(touchedBefore, 100);
        for (RunJournal.Run run : abandoned) {
            try (TraceScope ignored = TraceScope.open(run.traceId())) {
                Orchestration definition = definitions.get(run.serviceId());
                if (definition == null) {
                    log.warn("orchestration.unrecoverable", "service", run.serviceId(), "executionId", run.executionId());
                    continue;
                }
                ExecutionContext context = ExecutionContext.of(run.traceId(), new Principal(run.principal(), run.roles()),
                        "recovery", compensationBudget).withOnBehalfOf(run.onBehalfOf());
                OrchestrationState state = new OrchestrationState(mapper, mapper.nullNode(), run.executionId(), context);
                if (compensate(run.serviceId(), compensable(definition.steps()).reversed(), state, context)) {
                    close(run.executionId());
                    log.info("orchestration.recovered", "service", run.serviceId(), "executionId", run.executionId());
                }
            }
        }
        return abandoned.size();
    }

    boolean acceptsIdempotencyKey(String serviceId) {
        Orchestration definition = definitions.get(serviceId);
        return journal != null && journal.remembersKeys() && definition != null && !compensable(definition.steps()).isEmpty();
    }

    /** The caller and user are part of the key, so nobody can read someone else's response by guessing a key. */
    private RunJournal.Key key(String serviceId, JsonNode request, ExecutionContext context) {
        String scope = String.join("\0", serviceId, String.valueOf(context.embeddedService()), context.principal().id(),
                context.onBehalfOf() == null ? "" : context.onBehalfOf(), context.idempotencyKey());
        return new RunJournal.Key(sha256(scope.getBytes(StandardCharsets.UTF_8)), sha256(mapper.writeValueAsBytes(request)));
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void close(String executionId) {
        try {
            journal.compensated(executionId);
        } catch (RuntimeException e) {
            // Harmless: recovery will compensate the run once more.
            log.error("orchestration.journal_failed", e, "executionId", executionId);
        }
    }

    private static List<Call> compensable(Node node) {
        return switch (node) {
            case Chain chain -> chain.nodes().stream().flatMap(child -> compensable(child).stream()).toList();
            case Parallel parallel -> parallel.nodes().stream().flatMap(child -> compensable(child).stream()).toList();
            case Call call -> call.compensation() == null ? List.of() : List.of(call);
        };
    }

    private void run(Node node, OrchestrationState state, ConcurrentLinkedDeque<Call> undo, ExecutionContext context) {
        switch (node) {
            case Chain chain -> chain.nodes().forEach(child -> run(child, state, undo, context));
            case Parallel parallel -> runBranches(parallel, state, undo, context);
            case Call call -> runCall(call, state, undo, context);
        }
    }

    private void runBranches(Parallel parallel, OrchestrationState state, ConcurrentLinkedDeque<Call> undo, ExecutionContext context) {
        List<Future<?>> branches = new ArrayList<>();
        for (Node node : parallel.nodes()) {
            branches.add(executor.submit(() -> {
                try (TraceScope ignored = TraceScope.open(context.traceId())) {
                    run(node, state, undo, context);
                }
            }));
        }
        StrutworkException first = null;
        boolean interrupted = false;
        for (Future<?> branch : branches) {
            while (true) {
                try {
                    branch.get();
                    break;
                } catch (ExecutionException e) {
                    first = first == null ? StrutworkExceptions.from(e.getCause()) : first;
                    break;
                } catch (InterruptedException e) {
                    // Keep waiting: compensation must not start while a branch may still be making changes.
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (first != null) {
            throw first;
        }
    }

    private void runCall(Call call, OrchestrationState state, ConcurrentLinkedDeque<Call> undo, ExecutionContext context) {
        try {
            JsonNode result = invoker(call).invoke(new Invocation(call.service(), call.target(), key(call, state),
                    call.idempotent(), state.build(call.mappings())), context);
            state.complete(call.id(), result);
            if (call.compensation() != null) {
                undo.push(call);
            }
        } catch (RuntimeException e) {
            StrutworkException failure = StrutworkExceptions.from(e);
            if (call.compensation() != null && failure.status().isSystemFailure()) {
                undo.push(call);
            }
            if (!call.optional()) {
                throw failure;
            }
            log.warn("orchestration.optional_step_failed", "step", call.id(), "code", failure.code());
        }
    }

    /** Returns false when any step could not be undone. */
    private boolean compensate(String serviceId, Collection<Call> undo, OrchestrationState state, ExecutionContext context) {
        // The caller's thread may be interrupted after a timeout; compensation still has to run.
        boolean interrupted = Thread.interrupted();
        boolean clean = true;
        for (Call call : undo) {
            Compensation compensation = call.compensation();
            try {
                invoker(call).invoke(new Invocation(compensation.service(), call.target(), key(call, state), true,
                        state.build(compensation.mappings())), context);
                log.info("orchestration.compensated", "service", serviceId, "step", call.id());
            } catch (RuntimeException e) {
                clean = false;
                log.error("orchestration.compensation_failed", e, "service", serviceId, "step", call.id(),
                        "executionId", state.executionId());
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return clean;
    }

    private static String key(Call call, OrchestrationState state) {
        JsonNode key = call.key() == null ? null : state.read(call.key());
        return key == null ? null : key.asString();
    }

    private ProtocolInvoker invoker(Call call) {
        ProtocolInvoker invoker = invokers.get(call.protocol());
        if (invoker == null) {
            throw new IllegalStateException("protocol " + call.protocol() + " is not available");
        }
        return invoker;
    }

    @Override
    public void close() {
        executor.close();
    }
}
