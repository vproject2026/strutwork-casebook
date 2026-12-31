# Casebook

**A customer was charged, but there is no order. Casebook finds out why, shows the evidence, and changes its mind when the facts do.**

When a checkout fails half-way, the order, payment and stock systems end up telling different stories. A support engineer then
compares three screens by hand and pastes the result into a ticket, which is out of date by the time someone reads it.

Casebook asks the three systems, records what each one said, and decides what is wrong and what to do about it. Everything goes on a
[Stateful Swarms](https://github.com/dl1683/irys-stateful-swarms) blackboard, where a decision is tied to the evidence under it. When a
fact changes or another agent disputes it, the decision reopens by itself.

Casebook recommends. It never changes an order, a payment or a reservation.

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

## What it finds

| Verdict | Meaning |
|---|---|
| `CHARGED_WITHOUT_ORDER` | Money was captured, but there is no active order |
| `ORDER_WITHOUT_PAYMENT` | The order is placed, but no money was captured |
| `AMOUNT_MISMATCH` | The captured amount differs from the order |
| `STOCK_LEAK` | Goods are reserved for an order that is not active |
| `ORDER_WITHOUT_STOCK` | The order is placed, but nothing is reserved |
| `CONSISTENT` | The three systems agree |

One case can have several verdicts.

## How it works

```
 order system ─┐                        ┌─ observations: exact answers, each with an evidence file
 payment system├─> case.investigate ──> │  claims: findings, each resting on observations      ──> decision
 stock system ─┘   (asked in parallel)  └─ questions: systems that did not answer
                                              Blackboard MCP server
                                                     ^
                              other agents dispute or add records on the same board
```

**Stateful Swarms** is the memory, and the only state Casebook has. It uses the original Blackboard MCP server, unmodified, over MCP:

- An observation quotes the source's exact answer. The server compares the quote with the evidence file on every read, so an edited file shows.
- A decision lists its observations and claims as its basis. Withdrawing or disputing one reopens the decision. The server does that, not Casebook.
- Every write carries a key made from the record it follows. A run that dies half-way is finished by the next one, with nothing recorded twice.

**[Strutwork](https://github.com/vproject2026/strutwork)** is the service framework around it:

- [`case-investigate.xml`](casebook-service/src/main/resources/orchestrations/case-investigate.xml) describes the flow: three optional calls in parallel, then the update.
- The Blackboard is an [integration adapter](casebook-service/src/main/java/dev/casebook/BlackboardAdapter.java), so it gets time limits, retries and a circuit breaker. If its process dies, the next attempt starts a new one.
- Access control, request validation and the MCP endpoint come from the framework.

The investigators are fixed rules, not a language model: the same evidence always gives the same verdict. Language models can take part
through the board, where they can dispute a verdict but not quietly replace the evidence for it.

### Add an investigator

Write one class. It is picked up at start.

```java
@Component
class RefundInvestigator implements Investigator {
    public List<Finding> examine(Evidence evidence) { ... }
}
```

## Let an agent join

**Read cases.** Casebook offers one read-only MCP tool at `http://localhost:8090/mcp`. In the demo the key is `Bearer demo-agent-key`.

**Dispute and add records.** Give the agent the same Blackboard server and the same directories:

```json
{
  "mcpServers": {
    "blackboard": {
      "command": "node",
      "args": ["/path/to/strutwork-casebook/vendor/blackboard-mcp/index.mjs"],
      "env": {
        "BLACKBOARD_STORAGE_DIR": "/path/to/strutwork-casebook/data/boards",
        "BLACKBOARD_CORPUS_DIR": "/path/to/strutwork-casebook/data/evidence"
      }
    }
  }
}
```

The board of order ORD-1002 is called `case-ORD-1002`. Both ways are tested with scripted MCP clients, not yet with a real language model.

## API

`POST /api/v1/services/<service>` with an `x-api-key` header.

| Service | Role | Body |
|---|---|---|
| `case.investigate` | `INVESTIGATOR` | `{"reference":"ORD-1002"}` |
| `case.get` | `INVESTIGATOR` or `CASE_READ` | `{"reference":"ORD-1002"}` |
| `case.challenge` | `INVESTIGATOR` | `{"reference":"ORD-1002","recordId":"r2","reason":"..."}` |
| `case.answer` | `INVESTIGATOR` | `{"reference":"ORD-1002","recordId":"r6","reason":"..."}` |

```bash
curl -s localhost:8090/api/v1/services/case.investigate \
  -H 'x-api-key: demo-investigator-key' -H 'content-type: application/json' -d '{"reference":"ORD-1003"}'
```

## Connect real systems

Casebook asks each system through its own address (`ORDERS_URL`, `PAYMENTS_URL`, `STOCK_URL`) and key. Each must answer
`order.status`, `payment.status` or `stock.reservation` as [`shop-service`](shop-service/src/main/java/dev/casebook/shop) does. Two
rules matter: answer `"found": false` for an unknown order, and fail when you cannot tell.

See [`application.yml`](casebook-service/src/main/resources/application.yml) for all settings. Start without the `demo` profile: that
profile has public keys and buttons that change data.

## Tests

```bash
mvn verify                # unit tests, including the framework's own
node scripts/e2e.mjs      # starts both services and checks them from outside
```

The tests use the real Blackboard server. One of them stops an investigation just before and just after every single write, runs it
again, and compares the result with a case that was never interrupted. The end-to-end script also kills Casebook with `SIGKILL`, sends
twenty investigations at once, and lets a second process dispute the evidence.

## Limits

- Run one Casebook per data directory. The board itself is safe with several writers, but the lock that keeps two investigations of one case apart is inside the process.
- Anyone who can write to the board directory is trusted. The evidence check finds edited evidence files; it does not prove who wrote a record.
- An investigation runs when someone asks for it. Casebook does not watch the source systems.
- The shop is a stand-in. Casebook has not run against real order, payment or stock systems.

## Licence

Apache 2.0. The copies of Strutwork (Apache 2.0) and Blackboard MCP (MIT) are described in [NOTICE](NOTICE).
