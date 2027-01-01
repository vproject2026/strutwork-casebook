# Casebook

**Your services disagree. Casebook finds out why, shows the evidence, and changes its mind when the facts do.**

When a process that spans several microservices fails half-way, each service ends up telling a different story: a customer was charged,
but there is no order; a booking was cancelled, but its invoice is paid. Someone then compares screens by hand and pastes the result
into a ticket, which is out of date by the time anyone reads it.

Casebook asks the services, records what each one said, and decides what is wrong and what to do about it. Everything goes on a
[Stateful Swarms](https://github.com/dl1683/irys-stateful-swarms) blackboard, where a decision is tied to the evidence under it. When a
fact changes or another agent disputes it, the decision reopens by itself.

**It works with your existing Java services.** You describe their JSON endpoints and your rules in one YAML file. The services need no
library, no agent and no code change, and it does not matter which framework they use.

Casebook recommends. It never changes the systems it asks.

![Casebook after a second agent disputed the payment evidence](docs/casebook.png)

## Run it

You need Java 21, Maven 3.9 and Node.js 18 or later. No API key, database or Docker.

```bash
./demo.sh
```

Open <http://localhost:8090>. The first run builds everything, which takes a few minutes.

Try this:

1. Choose **ORD-1002** and press **Investigate**. The customer paid 2999.00 and no order exists.
2. In another terminal, let a second agent dispute the payment evidence:
   ```bash
   node scripts/second-agent.mjs ORD-1002
   ```
   It is a separate process that shares only the board. The page shows the decision reopen within three seconds.
3. Press **Answer** on the challenge, then **Investigate** again.
4. Press **Fix this order**, then **Investigate**. The old evidence is withdrawn and the verdict changes. The history stays.
5. Press **Take payments offline**, then **Investigate**. Casebook says it does not know, instead of reading silence as "not paid".

Then stop it and run the second example, a hotel with an ordinary Spring Boot service:

```bash
./demo.sh bookings
```

The program is the same; only [the configuration](examples/bookings.yml) is different. Case `bk-3` was cancelled after the guest paid.

## Use it with your services

Create `casebook.yml`, or point `CASEBOOK_CONFIG` to another file.

```yaml
casebook:
  systems:
    - id: booking
      url: http://bookings:8080
      path: /bookings/{reference}
      headers: { Authorization: "Bearer ${BOOKINGS_TOKEN}" }
      fields: { status: /state, total: /price/total }        # name in rules: JSON Pointer in the answer
    - id: invoice
      url: http://invoices:8080
      path: /invoices
      query: { bookingId: "{reference}" }
      found: /0                                              # the answer is a list; empty means no invoice
      fields: { status: /0/state, amount: /0/amount }

  rules:
    - code: PAID_BUT_CANCELLED
      systems: [booking, invoice]
      when: booking.status == 'CANCELLED' and invoice.status == 'PAID'
      says: The guest paid {invoice.amount}, but {booking.says}.
      advice: Refund {invoice.amount}, or confirm the booking again.
```

Then start Casebook with a key for its callers:

```bash
export INVESTIGATOR_KEY_SHA256=$(printf %s "$MY_KEY" | sha256sum | cut -d' ' -f1)
java -jar casebook-service/target/casebook-service.jar
```

**Systems**

- Two or more, each a JSON endpoint called with `GET` or `POST` (`method`, `body`). `{reference}` stands for the case reference.
- A 404 means "no record". Set `notFoundText` to a word from your own 404 answer, so that a wrong address is not read as "no record".
- `found` is for services that answer 200 when they have no record: it points to a flag or to the first element of a list.
- Only the listed fields are stored. Names, card numbers and everything else in the answer are dropped.
- A field that is missing counts as no answer, so a changed API never turns into a wrong verdict. End a pointer with `?` if the field may be missing.
- The time limit is one second. For a slower service, set `strutwork.resilience.instances.<id>.timeout`.

**Rules**

- `when` is a [Spring expression](https://docs.spring.io/spring-framework/reference/core/expressions.html) over `system.field`. It can compare and calculate, but cannot call Java.
- Every system also has `found`, and `says`, such as "the booking is CANCELLED".
- `#money(x)` prints cents as `29.99`. `#number(x)` reads a number that was sent as text.
- A misspelt system or field stops Casebook at start.

A check that needs real code is one class:

```java
@Component
class RefundInvestigator implements Investigator {
    public List<Finding> examine(Evidence evidence) { ... }
}
```

## What the shop example finds

| Verdict | Meaning |
|---|---|
| `CHARGED_WITHOUT_ORDER` | Money was captured, but there is no active order |
| `ORDER_WITHOUT_PAYMENT` | The order is placed, but no money was captured |
| `AMOUNT_MISMATCH` | The captured amount differs from the order |
| `STOCK_LEAK` | Goods are reserved for an order that is not active |
| `ORDER_WITHOUT_STOCK` | The order is placed, but nothing is reserved |
| `CONSISTENT` | The three systems agree |

One case can have several verdicts. They come from [`examples/shop.yml`](examples/shop.yml).

## How it works

```
 service A ─┐                        ┌─ observations: what each service said, each with an evidence file
 service B ─┼─> case.investigate ──> │  claims: mismatches, each resting on observations   ──> decision
 service C ─┘   (asked in parallel)  └─ questions: services that did not answer
                                          Blackboard MCP server
                                                   ^
                            other agents dispute or add records on the same board
```

**Stateful Swarms** is the memory, and the only state Casebook has. It uses the original Blackboard MCP server, unmodified, over MCP:

- An observation quotes what the service answered. The server compares the quote with the evidence file on every read, so an edited file shows.
- A decision lists its observations and claims as its basis. Withdrawing or disputing one reopens the decision. The server does that, not Casebook.
- Every write carries a key made from the record it follows. A run that dies half-way is finished by the next one, with nothing recorded twice.

**Casebook** does the rest:

- Each of your services gets its own time limit, retries and circuit breaker, so an outage of one never closes the way to the others.
- The Blackboard is called [with the same protection](casebook-service/src/main/java/dev/casebook/BlackboardAdapter.java). If its process dies, the next attempt starts a new one.
- Callers need a key, and every request is validated.

The investigators are fixed rules, not a language model: the same evidence always gives the same verdict. Language models can take part
through the board, where they can dispute a verdict but not quietly replace the evidence for it.

## Let an agent join

**Read cases.** Casebook offers one read-only MCP tool at `http://localhost:8090/mcp`. In the demo the key is `Bearer demo-agent-key`.

**Dispute and add records.** Give the agent the same Blackboard server and the same directories:

```json
{
  "mcpServers": {
    "blackboard": {
      "command": "node",
      "args": ["/path/to/casebook/vendor/blackboard-mcp/index.mjs"],
      "env": {
        "BLACKBOARD_STORAGE_DIR": "/path/to/casebook/data/boards",
        "BLACKBOARD_CORPUS_DIR": "/path/to/casebook/data/evidence"
      }
    }
  }
}
```

The board of ORD-1002 is called `case-ORD-1002`. References with small letters get a hash at the end, see [`second-agent.mjs`](scripts/second-agent.mjs). Both ways are tested with scripted MCP clients, not yet with a real language model.

## API

`POST /api/v1/services/<service>` with an `x-api-key` header.

| Service | Role | Body |
|---|---|---|
| `case.investigate` | `INVESTIGATOR` | `{"reference":"ORD-1002"}` |
| `case.get` | `INVESTIGATOR` or `CASE_READ` | `{"reference":"ORD-1002"}` |
| `case.about` | `INVESTIGATOR` or `CASE_READ` | `{}` |
| `case.challenge` | `INVESTIGATOR` | `{"reference":"ORD-1002","recordId":"r2","reason":"..."}` |
| `case.answer` | `INVESTIGATOR` | `{"reference":"ORD-1002","recordId":"r6","reason":"..."}` |

```bash
curl -s localhost:8090/api/v1/services/case.investigate \
  -H 'x-api-key: demo-investigator-key' -H 'content-type: application/json' -d '{"reference":"ORD-1003"}'
```

See [`application.yml`](casebook-service/src/main/resources/application.yml) for all settings. Use the `demo` profile only on your own
machine: it has public keys, the page and buttons that change data.

## What is in this repository

| Path | Content |
|---|---|
| [`casebook-service`](casebook-service) | Casebook |
| [`examples`](examples) | Two configurations, and the demo services they describe |
| [`scripts`](scripts) | The second agent of the demo, and the end-to-end checks |
| [`vendor`](vendor) | Copies of the Blackboard MCP server and of Strutwork, the Java framework Casebook is written with |

## Tests

```bash
mvn verify                # unit tests
node scripts/e2e.mjs      # starts Casebook with both examples and checks it from outside
```

The tests use the real Blackboard server. One of them stops an investigation just before and just after every single write, runs it
again, and compares the result with a case that was never interrupted. The end-to-end script also kills Casebook with `SIGKILL`, sends
twenty investigations at once, lets a second process dispute the evidence, and runs the hotel example against its plain Spring Boot service.

## Limits

- Run one Casebook per data directory. The board itself is safe with several writers, but the lock that keeps two investigations of one case apart is inside the process.
- Anyone who can write to the board directory is trusted. The evidence check finds edited evidence files; it does not prove who wrote a record.
- It reads running services over HTTP. It does not read source code, databases or message queues, and it does not guess your rules.
- From a list it reads the elements you point to, such as the first one, not all of them.
- An investigation runs when someone asks for it. Casebook does not watch the source systems.
- Both examples are stand-ins. Casebook has not run against production systems yet.

## Licence

Apache 2.0. The copies of Strutwork (Apache 2.0) and Blackboard MCP (MIT) are described in [NOTICE](NOTICE).
