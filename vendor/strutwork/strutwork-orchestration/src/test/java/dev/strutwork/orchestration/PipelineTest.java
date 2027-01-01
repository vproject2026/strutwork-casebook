package dev.strutwork.orchestration;

import dev.strutwork.core.engine.AuthorizationInterceptor;
import dev.strutwork.core.engine.CacheInterceptor;
import dev.strutwork.core.engine.ServiceEntryPoint;
import dev.strutwork.core.engine.ServiceDispatcher;
import dev.strutwork.core.engine.ServiceInterceptor;
import dev.strutwork.core.engine.ServiceLifecycle;
import dev.strutwork.core.engine.ServiceRegistry;
import dev.strutwork.core.engine.ValidationInterceptor;
import dev.strutwork.core.error.BusinessException;
import dev.strutwork.core.error.SystemException;
import dev.strutwork.core.logging.StructuredLogger;
import dev.strutwork.core.model.ExecutionContext;
import dev.strutwork.core.model.ServiceResponse;
import dev.strutwork.core.model.Outcome;
import dev.strutwork.core.model.Principal;
import dev.strutwork.core.model.RawRequest;
import dev.strutwork.core.service.CachePolicy;
import dev.strutwork.core.service.LogicService;
import dev.strutwork.core.service.StrutService;
import dev.strutwork.core.service.ServiceDescriptor;
import dev.strutwork.core.spi.ResponseCache;
import dev.strutwork.core.spi.RunJournal;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Exercises the core request path and the orchestration engine together, without Spring. */
class PipelineTest {

    private final JsonMapper mapper = JsonMapper.shared();
    private final StructuredLogger log = new StructuredLogger(PipelineTest.class, String::valueOf);
    private final List<String> trail = new CopyOnWriteArrayList<>();
    private final ServiceRegistry registry = new ServiceRegistry();
    private final MapCache cache = new MapCache();
    private final List<ServiceInterceptor> interceptors = List.of(
            new CacheInterceptor(cache, mapper, log), new ValidationInterceptor(), new AuthorizationInterceptor());
    private final ServiceDispatcher dispatcher =
            new ServiceDispatcher(registry, new ServiceLifecycle(interceptors, log), mapper, log);
    private final ServiceEntryPoint endpoint = new ServiceEntryPoint(registry, dispatcher,
            key -> key.equals("good") ? Optional.of(new Principal("ann", Set.of("USER"))) : Optional.empty(),
            List.of(), mapper, log, new ServiceEntryPoint.Settings(100, Duration.ofSeconds(5), 2));
    private OrchestrationEngine engine;
    private MapJournal journal;

    @AfterEach
    void close() {
        if (engine != null) {
            engine.close();
        }
    }

    @Test
    void endpointEnforcesAccess() {
        registry.register(List.of(
                service("open.svc", b -> b.exposed().publicAccess()), service("user.svc", b -> b.exposed().roles("USER")),
                service("admin.svc", b -> b.exposed().roles("ADMIN")), service("hidden.svc", b -> b)));
        assertThat(call("open.svc", null).status()).isEqualTo(Outcome.SUCCESS);
        assertThat(call("open.svc", "bad").status()).isEqualTo(Outcome.UNAUTHENTICATED);
        assertThat(call("user.svc", null).status()).isEqualTo(Outcome.UNAUTHENTICATED);
        assertThat(call("user.svc", "good").status()).isEqualTo(Outcome.SUCCESS);
        assertThat(call("admin.svc", "good").status()).isEqualTo(Outcome.FORBIDDEN);
        assertThat(call("hidden.svc", "good").head().code()).isEqualTo(call("absent.svc", "good").head().code());
    }

    @Test
    void endpointRejectsBadInputAndReplacesUnsafeTraceIds() {
        registry.register(List.of(service("open.svc", b -> b.exposed().publicAccess())));
        assertThat(send("open.svc", "{", null).status()).isEqualTo(Outcome.INVALID_REQUEST);
        assertThat(send("open.svc", " ".repeat(101), null).head().message()).contains("too large");
        assertThat(send("open.svc", "{}", "bad\ntrace id").head().traceId()).matches("[a-f0-9-]{36}");
        assertThat(send("open.svc", "{}", "trace-0001").head().traceId()).isEqualTo("trace-0001");
    }

    @Test
    void endpointRefusesWorkBeyondItsCapacity() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(2);
        var leave = new java.util.concurrent.CountDownLatch(1);
        registry.register(List.of(new LogicService<JsonNode, JsonNode>(
                ServiceDescriptor.of("slow.svc", JsonNode.class, JsonNode.class).exposed().publicAccess().build()) {
            @Override
            protected JsonNode execute(JsonNode request, ExecutionContext context) {
                entered.countDown();
                try {
                    leave.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                return request;
            }
        }));
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = threads.submit(() -> call("slow.svc", null));
            var second = threads.submit(() -> call("slow.svc", null));
            entered.await();
            assertThat(call("slow.svc", null).status()).isEqualTo(Outcome.OVERLOADED);
            leave.countDown();
            assertThat(first.get().status()).isEqualTo(Outcome.SUCCESS);
            assertThat(second.get().status()).isEqualTo(Outcome.SUCCESS);
        }
        assertThat(call("slow.svc", null).status()).isEqualTo(Outcome.SUCCESS);
    }

    @Test
    void unexpectedFailuresDoNotLeakDetail() {
        registry.register(List.of(failing("open.svc", new IllegalStateException("db password is hunter2"), b -> b.exposed().publicAccess())));
        ServiceResponse<JsonNode> response = call("open.svc", null);
        assertThat(response.status()).isEqualTo(Outcome.SYSTEM_ERROR);
        assertThat(response.toString()).doesNotContain("hunter2");
    }

    @Test
    void cacheServesFreshThenStaleAndSeparatesCallers() {
        var broken = new boolean[1];
        var service = new LogicService<JsonNode, JsonNode>(ServiceDescriptor.of("c.svc", JsonNode.class, JsonNode.class)
                .cache(CachePolicy.of(Duration.ofMinutes(1)).staleFor(Duration.ofHours(1))).build()) {
            @Override
            protected JsonNode execute(JsonNode request, ExecutionContext context) {
                trail.add("run");
                if (broken[0]) {
                    throw new IllegalStateException("down");
                }
                return mapper.createObjectNode().put("n", trail.size());
            }
        };
        registry.register(List.of(service, service("c.write", b -> b.evicts("c.svc"))));
        ExecutionContext ann = context("ann");
        dispatcher.dispatch("c.svc", mapper.createObjectNode(), ann);
        assertThat(dispatcher.dispatch("c.svc", mapper.createObjectNode(), ann).meta()).containsEntry("cache", "hit");
        assertThat(trail).hasSize(1);
        assertThat(dispatcher.dispatch("c.svc", mapper.createObjectNode(), context("bob")).meta()).doesNotContainKey("cache");
        assertThat(dispatcher.dispatch("c.svc", mapper.createObjectNode(), ann.withRefresh(true)).body().get("n").intValue()).isEqualTo(3);

        broken[0] = true;
        assertThat(dispatcher.dispatch("c.svc", mapper.createObjectNode(), ann.withRefresh(true)).meta()).containsEntry("cache", "stale");
        dispatcher.dispatch("c.write", mapper.createObjectNode(), ann);
        assertThat(dispatcher.dispatch("c.svc", mapper.createObjectNode(), ann).status()).isEqualTo(Outcome.SYSTEM_ERROR);

        broken[0] = false;
        cache.down = true;
        assertThat(dispatcher.dispatch("c.svc", mapper.createObjectNode(), ann).status()).isEqualTo(Outcome.SUCCESS);
    }

    @Test
    void mapsDataBetweenSteps() {
        start("""
                <steps>
                  <call id="one" service="a.one"><map to="nested.name" from="request.items.1"/><map to="kind" value="x"/></call>
                  <call id="two" service="a.two"><map to="copy" from="steps.one.nested.name"/><map to="gone" from="steps.one.none"/></call>
                </steps>
                <response><map to="result" from="steps.two.copy"/><map to="user" from="context.userId"/></response>""",
                service("a.one", b -> b), service("a.two", b -> b));
        JsonNode result = engine.run("flow.x", mapper.readTree("{\"items\":[\"p\",\"q\"]}"), context("ann"));
        assertThat(result).isEqualTo(mapper.readTree("{\"result\":\"q\",\"user\":\"ann\"}"));
    }

    @Test
    void parallelBranchesReallyOverlap() {
        CountDownLatch both = new CountDownLatch(2);
        start("""
                <steps><parallel><call id="one" service="a.one"/><call id="two" service="a.two"/></parallel></steps>
                <response><map to="ok" value="yes"/></response>""", meeting("a.one", both), meeting("a.two", both));
        assertThat(engine.run("flow.x", mapper.createObjectNode(), context("ann")).get("ok").stringValue()).isEqualTo("yes");
    }

    @Test
    void failureCompensatesInReverseAndSkipsStepsThatCleanlyRefused() {
        start("""
                <steps>
                  <call id="one" service="a.one"><compensate service="undo.one"/></call>
                  <call id="two" service="a.two"><compensate service="undo.two"/></call>
                  <call id="bad" service="a.bad"><compensate service="undo.bad"/></call>
                </steps>
                <response><map to="ok" value="yes"/></response>""",
                service("a.one", b -> b), service("a.two", b -> b), failing("a.bad", new BusinessException("REFUSED", "no"), b -> b),
                service("undo.one", b -> b), service("undo.two", b -> b), service("undo.bad", b -> b));
        assertThatThrownBy(() -> engine.run("flow.x", mapper.createObjectNode(), context("ann"))).isInstanceOf(BusinessException.class);
        assertThat(trail).containsExactly("a.one", "a.two", "undo.two", "undo.one");
    }

    @Test
    void unknownOutcomeIsCompensatedAndOneFailedUndoDoesNotStopTheRest() {
        start("""
                <steps>
                  <call id="one" service="a.one"><compensate service="undo.one"/></call>
                  <call id="bad" service="a.bad"><compensate service="undo.bad"/></call>
                </steps>
                <response><map to="ok" value="yes"/></response>""",
                service("a.one", b -> b), failing("a.bad", new IllegalStateException("lost connection"), b -> b),
                service("undo.one", b -> b), failing("undo.bad", new IllegalStateException("still down"), b -> b));
        assertThatThrownBy(() -> engine.run("flow.x", mapper.createObjectNode(), context("ann"))).isInstanceOf(SystemException.class);
        assertThat(trail).containsExactly("a.one", "undo.one");
    }

    @Test
    void recoveryRetriesAFailedUndoUntilItWorks() {
        journal = new MapJournal();
        var undoWorks = new boolean[1];
        var undo = new Echo("undo.one", b -> b, () -> {
            if (!undoWorks[0]) {
                throw new IllegalStateException("down");
            }
            trail.add("undo.one");
        });
        start("""
                <steps>
                  <call id="one" service="a.one"><compensate service="undo.one"/></call>
                  <call id="bad" service="a.bad"/>
                </steps>
                <response><map to="ok" value="yes"/></response>""",
                service("a.one", b -> b), failing("a.bad", new BusinessException("NO", "no"), b -> b), undo);
        assertThatThrownBy(() -> engine.run("flow.x", mapper.createObjectNode(), context("ann"))).isInstanceOf(BusinessException.class);
        engine.recover(Instant.now());
        assertThat(journal.runs).hasSize(1);
        undoWorks[0] = true;
        engine.recover(Instant.now());
        assertThat(journal.runs).isEmpty();
        assertThat(trail).containsExactly("a.one", "undo.one");
    }

    @Test
    void runTakenOverByRecoveryIsNotReportedAsSuccess() {
        journal = new MapJournal();
        start("""
                <steps><call id="one" service="a.one"><compensate service="undo.one"/></call></steps>
                <response><map to="ok" value="yes"/></response>""",
                new Echo("a.one", b -> b, () -> engine.recover(Instant.now())), service("undo.one", b -> b));
        assertThatThrownBy(() -> engine.run("flow.x", mapper.createObjectNode(), context("ann"))).isInstanceOf(IllegalStateException.class);
        assertThat(trail).containsExactly("undo.one", "undo.one");
    }

    @Test
    void repeatingAKeyedRequestRunsItOnce() {
        startKeyed(service("a.one", b -> b));
        ServiceResponse<JsonNode> first = keyed("{\"v\":1}", "key-00001");
        assertThat(first.body().get("v").intValue()).isEqualTo(1);
        assertThat(keyed("{\"v\":1}", "key-00001").body()).isEqualTo(first.body());
        assertThat(trail).containsExactly("a.one");
        assertThat(keyed("{\"v\":2}", "key-00001").head().code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(keyed("{\"v\":1}", "key-00002").status()).isEqualTo(Outcome.SUCCESS);
        assertThat(keyed("{\"v\":1}", "short").status()).isEqualTo(Outcome.INVALID_REQUEST);
        assertThat(trail).containsExactly("a.one", "a.one");
    }

    @Test
    void aKeyIsBusyWhileItsRequestRunsAndFreeOnceItWasUndone() {
        var nested = new ArrayList<String>();
        var broken = new boolean[] {true};
        startKeyed(new Echo("a.one", b -> b, () -> {
            nested.add(keyed("{}", "key-00001").head().code());
            trail.add("a.one");
            if (broken[0]) {
                throw new IllegalStateException("lost connection");
            }
        }));
        assertThat(keyed("{}", "key-00001").status()).isEqualTo(Outcome.SYSTEM_ERROR);
        assertThat(nested).containsExactly("REQUEST_IN_PROGRESS");
        assertThat(trail).containsExactly("a.one", "undo.one");
        broken[0] = false;
        assertThat(keyed("{}", "key-00001").status()).isEqualTo(Outcome.SUCCESS);
        assertThat(trail).containsExactly("a.one", "undo.one", "a.one");
    }

    @Test
    void aKeyIsRefusedWhereItWouldNotHelp() {
        registry.register(List.of(service("plain.svc", b -> b.exposed()), service("read.svc", b -> b.exposed().readOnly())));
        assertThat(keyed("plain.svc", "{}", "key-00001", null).head().code()).isEqualTo("IDEMPOTENCY_NOT_SUPPORTED");
        assertThat(keyed("read.svc", "{}", "key-00001", null).status()).isEqualTo(Outcome.SUCCESS);
    }

    @Test
    void onlyTrustedCallersMayActForUsers() {
        registry.register(List.of(new LogicService<JsonNode, JsonNode>(
                ServiceDescriptor.of("who.svc", JsonNode.class, JsonNode.class).exposed().build()) {
            @Override
            protected JsonNode execute(JsonNode request, ExecutionContext context) {
                return mapper.createObjectNode().put("user", context.userId());
            }
        }));
        assertThat(keyed("who.svc", "{}", null, "bob").head().code()).isEqualTo("MAY_NOT_ACT_FOR_USERS");
        assertThat(call("who.svc", "good").body().get("user").stringValue()).isEqualTo("ann");
        ServiceEntryPoint trusting = new ServiceEntryPoint(registry, dispatcher,
                key -> Optional.of(new Principal("app", Set.of(), true)), List.of(), mapper, log,
                new ServiceEntryPoint.Settings(100, Duration.ofSeconds(5), 2));
        assertThat(trusting.handle(request("who.svc", "{}", null, "bob")).body().get("user").stringValue()).isEqualTo("bob");
        assertThat(trusting.handle(request("who.svc", "{}", null, "b\nob")).status()).isEqualTo(Outcome.INVALID_REQUEST);
    }

    @Test
    void aReadOnlyFlowCannotReachAServiceThatChangesData() {
        engine = engine("""
                <steps><call id="read" service="a.read"/><call id="write" service="a.write"/></steps>
                <response><map to="ok" value="yes"/></response>""");
        registry.register(List.of(service("a.read", b -> b.readOnly()), service("a.write", b -> b),
                new FlowService<JsonNode, JsonNode>(
                        ServiceDescriptor.of("flow.x", JsonNode.class, JsonNode.class).exposed().readOnly().build(), engine) {
                }));
        assertThat(call("flow.x", "good").head().code()).isEqualTo("READ_ONLY");
        assertThat(trail).containsExactly("a.read");
    }

    @Test
    void onlyReadOnlyServicesCanBeTools() {
        assertThatThrownBy(() -> service("a.one", b -> b.exposed().schema("x.json").tool("Does something")))
                .hasMessageContaining("read-only");
        assertThatThrownBy(() -> registry.register(List.of(service("out.er", b -> b),
                service("in.ner", b -> b.exposed().schema("x.json").readOnly().tool("Reads").embeddedIn("out.er")))))
                .hasMessageContaining("out.er must be read-only");
    }

    @Test
    void optionalStepMayFail() {
        start("""
                <steps><call id="bad" service="a.bad" optional="true"/></steps>
                <response><map to="ok" value="yes"/><map to="bad" from="steps.bad.x"/></response>""",
                failing("a.bad", new IllegalStateException("x"), b -> b));
        assertThat(engine.run("flow.x", mapper.createObjectNode(), context("ann")).has("bad")).isFalse();
    }

    @Test
    void embeddedServiceRunsInsideItsOuterOrchestration() {
        engine = engine("""
                <steps><call id="before" service="a.one"/><call id="inner" service="$inner$"><map to="v" from="request.v"/></call></steps>
                <response><map to="wrapped" from="steps.inner.v"/></response>""");
        var outer = new FlowService<JsonNode, JsonNode>(
                ServiceDescriptor.of("flow.x", JsonNode.class, JsonNode.class).build(), engine) {
        };
        registry.register(List.of(outer, service("a.one", b -> b), service("in.ner", b -> b.exposed().embeddedIn("flow.x"))));
        engine.verify(List.of("flow.x"));
        ServiceResponse<JsonNode> response = send("in.ner", "{\"v\":5}", null, "good");
        assertThat(response.body().get("wrapped").intValue()).isEqualTo(5);
        assertThat(trail).containsExactly("a.one", "in.ner");
    }

    @Test
    void mistakesInDefinitionsStopStartup() {
        registry.register(List.of(service("a.one", b -> b)));
        String response = "<response><map to=\"ok\" value=\"yes\"/></response>";
        engine = engine("<steps><call id=\"x\" service=\"a.none\"/></steps>" + response);
        assertThatThrownBy(() -> engine.verify(List.of("flow.x"))).hasMessageContaining("step x").hasMessageContaining("a.none");
        assertThatThrownBy(() -> engine.verify(List.of("flow.other"))).hasMessageContaining("flow.other");
        assertThatThrownBy(() -> parse("<steps><call id=\"x\"/></steps>" + response)).hasMessageContaining("service");
        assertThatThrownBy(() -> parse("<steps><call id=\"x\" service=\"a\"/><call id=\"x\" service=\"a\"/></steps>" + response))
                .hasMessageContaining("used twice");
        assertThatThrownBy(() -> new OrchestrationParser().parse(new ByteArrayInputStream(
                "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><x>&e;</x>".getBytes()), "evil")).hasMessageContaining("DOCTYPE");
    }

    private void start(String xml, StrutService<?, ?>... services) {
        registry.register(List.of(services));
        engine = engine(xml);
        engine.verify(List.of());
    }

    private OrchestrationEngine engine(String xml) {
        return new OrchestrationEngine(List.of(parse(xml)), List.of(new LocalInvoker(dispatcher, registry)), mapper, log, Duration.ofSeconds(5), journal);
    }

    private static Orchestration parse(String xml) {
        String document = "<orchestration xmlns=\"urn:strutwork:orchestration:1\" service=\"flow.x\">" + xml + "</orchestration>";
        return new OrchestrationParser().parse(new ByteArrayInputStream(document.getBytes()), "test");
    }

    private void startKeyed(StrutService<JsonNode, JsonNode> step) {
        journal = new MapJournal();
        engine = engine("""
                <steps><call id="one" service="a.one"><map to="v" from="request.v"/><compensate service="undo.one"/></call></steps>
                <response><map to="v" from="steps.one.v"/></response>""");
        registry.register(List.of(step, service("undo.one", b -> b), new FlowService<JsonNode, JsonNode>(
                ServiceDescriptor.of("flow.x", JsonNode.class, JsonNode.class).exposed().build(), engine) {
        }));
    }

    private ServiceResponse<JsonNode> keyed(String body, String key) {
        return keyed("flow.x", body, key, null);
    }

    private ServiceResponse<JsonNode> keyed(String service, String body, String key, String user) {
        return endpoint.handle(request(service, body, key, user));
    }

    private static RawRequest request(String service, String body, String key, String user) {
        return new RawRequest(service, "test", body.getBytes(), null, "good", null, false, null, user, key);
    }

    private ServiceResponse<JsonNode> call(String service, String credential) {
        return send(service, "{}", null, credential);
    }

    private ServiceResponse<JsonNode> send(String service, String body, String traceId) {
        return send(service, body, traceId, null);
    }

    private ServiceResponse<JsonNode> send(String service, String body, String traceId, String credential) {
        return endpoint.handle(new RawRequest(service, "test", body.getBytes(), traceId, credential, null, false, null));
    }

    private static ExecutionContext context(String user) {
        return ExecutionContext.of("trace-0001", new Principal(user, Set.of()), "test", Duration.ofSeconds(5));
    }

    private StrutService<JsonNode, JsonNode> service(String id, UnaryOperator<ServiceDescriptor.Builder<JsonNode, JsonNode>> options) {
        return new Echo(id, options, () -> trail.add(id));
    }

    private StrutService<JsonNode, JsonNode> failing(String id, RuntimeException failure,
                                                  UnaryOperator<ServiceDescriptor.Builder<JsonNode, JsonNode>> options) {
        return new Echo(id, options, () -> {
            throw failure;
        });
    }

    private StrutService<JsonNode, JsonNode> meeting(String id, CountDownLatch both) {
        return new Echo(id, b -> b, () -> {
            both.countDown();
            try {
                assertThat(both.await(3, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static final class Echo extends LogicService<JsonNode, JsonNode> {
        private final Runnable action;

        private Echo(String id, UnaryOperator<ServiceDescriptor.Builder<JsonNode, JsonNode>> options, Runnable action) {
            super(options.apply(ServiceDescriptor.of(id, JsonNode.class, JsonNode.class)).build());
            this.action = action;
        }

        @Override
        protected JsonNode execute(JsonNode request, ExecutionContext context) {
            action.run();
            return request;
        }
    }

    private static final class MapJournal implements RunJournal {
        private final Map<String, Run> runs = new ConcurrentHashMap<>();
        private final Map<String, Entry> keys = new ConcurrentHashMap<>();

        private record Entry(String executionId, String fingerprint, byte[] response) {
        }

        @Override
        public boolean remembersKeys() {
            return true;
        }

        @Override
        public Claim startedWithKey(Run run, Key key) {
            Entry old = keys.putIfAbsent(key.hash(), new Entry(run.executionId(), key.fingerprint(), null));
            if (old == null) {
                started(run);
                return new Claim(ClaimStatus.STARTED, null);
            }
            return !old.fingerprint().equals(key.fingerprint()) ? new Claim(ClaimStatus.DIFFERENT_REQUEST, null)
                    : new Claim(old.response() == null ? ClaimStatus.IN_PROGRESS : ClaimStatus.FINISHED, old.response());
        }

        @Override
        public void finishedWithKey(String executionId, byte[] response) {
            finished(executionId);
            keys.replaceAll((hash, e) -> e.executionId().equals(executionId) ? new Entry(executionId, e.fingerprint(), response) : e);
        }

        @Override
        public void started(Run run) {
            runs.put(run.executionId(), run);
        }

        @Override
        public void finished(String executionId) {
            if (runs.remove(executionId) == null) {
                throw new IllegalStateException("taken over");
            }
        }

        @Override
        public void compensated(String executionId) {
            runs.remove(executionId);
            keys.values().removeIf(e -> e.executionId().equals(executionId));
        }

        @Override
        public List<Run> claimAbandoned(Instant touchedBefore, int limit) {
            return List.copyOf(runs.values());
        }
    }

    private static final class MapCache implements ResponseCache {
        private final Map<String, byte[]> entries = new ConcurrentHashMap<>();
        private boolean down;

        @Override
        public Optional<byte[]> get(String namespace, String key) {
            check();
            return Optional.ofNullable(entries.get(namespace + "/" + key));
        }

        @Override
        public void put(String namespace, String key, byte[] value, Duration ttl) {
            check();
            entries.put(namespace + "/" + key, value);
        }

        @Override
        public void evictNamespace(String namespace) {
            check();
            new ArrayList<>(entries.keySet()).stream().filter(k -> k.startsWith(namespace + "/")).forEach(entries::remove);
        }

        private void check() {
            if (down) {
                throw new IllegalStateException("cache down");
            }
        }
    }
}
