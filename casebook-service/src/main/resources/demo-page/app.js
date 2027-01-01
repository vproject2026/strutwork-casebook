"use strict";

// The public demo key. This page is only served in the demo profile.
const KEY = "demo-investigator-key";
// Shown when Casebook is set up for the demo shop.
const SHOP_ORDERS = [
  ["ORD-1001", "Went through normally"],
  ["ORD-1002", "Crashed after the charge"],
  ["ORD-1003", "Cancelled half-way"],
  ["ORD-1004", "Charged the wrong amount"],
];
// Shown when it is set up for the hotel example.
const BOOKINGS = [
  ["bk-1", "Went through normally"],
  ["bk-2", "Never invoiced"],
  ["bk-3", "Cancelled after payment"],
];
const VERDICTS = {
  CONSISTENT: "Everything agrees",
  CHARGED_WITHOUT_ORDER: "Charged without an order",
  ORDER_WITHOUT_PAYMENT: "Order without a payment",
  AMOUNT_MISMATCH: "Wrong amount charged",
  STOCK_LEAK: "Stock still held",
  ORDER_WITHOUT_STOCK: "Order without stock",
};
const STATES = {
  DECIDED: "Decided", INCONCLUSIVE: "Inconclusive", UNDER_REVIEW: "Under review", REOPENED: "Reopened",
};
const HEADLINES = {
  INCONCLUSIVE: "Not enough evidence", UNDER_REVIEW: "Someone has to look", REOPENED: "The decision no longer stands",
};
const $ = (id) => document.getElementById(id);
let cases = [];
let systems = [];
let selected = "";
let shown = "";
let busy = false;
let paymentsDown = false;

async function call(service, body) {
  const response = await fetch(`/api/v1/services/${service}`, {
    method: "POST", headers: { "content-type": "application/json", "x-api-key": KEY }, body: JSON.stringify(body),
  });
  const answer = await response.json();
  if (!response.ok) throw Object.assign(new Error(answer.head.message), { code: answer.head.code });
  return answer.body;
}

function element(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

const sentence = (text) => text[0].toUpperCase() + text.slice(1).toLowerCase();
const list = (names) => `${names.slice(0, -1).join(", ")} and ${names.at(-1)}`;

function showOrders() {
  $("orders").replaceChildren(...cases.map(([reference, story]) => {
    const button = element("button", "", reference);
    button.append(element("small", "", story));
    button.setAttribute("aria-current", String(reference === selected));
    button.onclick = () => { selected = reference; shown = ""; note(""); showOrders(); load(); };
    return button;
  }));
}

function show(view) {
  const key = JSON.stringify([selected, view]);
  if (key === shown) return;
  shown = key;
  const decided = view?.state === "DECIDED";
  const names = (codes) => codes.map((code) => VERDICTS[code] ?? sentence(code.replaceAll("_", " "))).join(", ");
  $("dot").className = "dot " + (!view ? "" : !decided ? "wait" : view.verdicts.includes("CONSISTENT") ? "good" : "bad");
  $("state").textContent = view ? `${selected}: ${STATES[view.state]}` : selected;
  $("verdict").textContent = !view ? "Not investigated yet" : decided ? names(view.verdicts) : HEADLINES[view.state];
  $("summary").textContent = view ? view.summary : `Investigate to ask the ${list(systems)} systems and open a case file.`;
  $("advice").textContent = view ? view.advice.join(" ") : "";
  $("previous").textContent = view?.previousVerdicts.length ? `Last decision: ${names(view.previousVerdicts)}` : "";

  const records = view?.records ?? [];
  const inUse = (record) => record.status !== "withdrawn" && record.status !== "resolved";
  $("evidence").replaceChildren(...systems.map((source) => {
    const card = element("article");
    card.append(element("h3", "", source[0].toUpperCase() + source.slice(1)));
    const record = records.find((r) => r.type === "observation" && inUse(r) && r.evidenceFile.includes(`/${source}-`));
    const silent = view?.unreachable.includes(source);
    const fact = record ? JSON.parse(record.quote) : null;
    card.append(element("strong", "", silent ? "No answer" : !fact ? "Not asked yet" : !fact.found ? "No record" : fact.status ? sentence(String(fact.status)) : "On record"));
    for (const line of facts(fact ?? {})) card.append(element("span", "", line));
    if (record) card.append(element("span", "muted", `${silent ? "Last known, " : ""}${record.id}, ${record.evidenceCheck === "verified" ? "matches its evidence file" : "does not match its evidence file"}`));
    return card;
  }));

  $("records-note").textContent = records.length
    ? "Newest first. Nothing is deleted: a record that no longer holds is withdrawn, and the decisions that rest on it reopen."
    : "Empty until the first investigation.";
  $("records").replaceChildren(...[...records].reverse().map((record) => {
    const row = element("li", inUse(record) ? "" : "gone");
    row.append(element("span", "id", record.id), element("span", "kind", record.type));
    const body = element("div", "body");
    body.append(element("span", "text", record.content));
    const details = [];
    if (record.basis.length) details.push(`Rests on ${record.basis.join(", ")}`);
    if (record.targets.length) details.push(`About ${record.targets.join(", ")}`);
    if (record.evidenceFile) details.push(record.evidenceFile);
    if (details.length) body.append(element("small", "", details.join(". ")));
    if (record.status !== "active") body.append(element("small", inUse(record) ? "flag" : "", record.status));
    row.append(body);
    if (record.status === "active" && ["observation", "claim", "decision"].includes(record.type)) {
      row.append(action("Challenge", record, "case.challenge"));
    } else if (record.type === "challenge" && inUse(record)) {
      row.append(action("Answer", record, "case.answer"));
    }
    return row;
  }));
}

/** Every configured field except the status, which is the card's title. */
function facts({ found, status, amountCents, quantity, sku, ...others }) {
  const lines = [];
  if (amountCents != null) lines.push((amountCents / 100).toFixed(2));
  if (quantity != null) lines.push(`${quantity} × ${sku}`);
  for (const [name, value] of Object.entries(others)) if (value != null) lines.push(`${name}: ${value}`);
  return lines;
}

function action(label, record, service) {
  const button = element("button", "", label);
  button.setAttribute("aria-label", `${label} ${record.id}`);
  button.onclick = () => {
    $("dialog-title").textContent = `${label} ${record.id}`;
    $("dialog-send").textContent = label;
    $("reason").value = "";
    $("dialog").returnValue = "";
    $("dialog").onclose = () => {
      if ($("dialog").returnValue !== "send") return;
      const reason = $("reason").value.trim();
      run(async () => {
        show(await call(service, { reference: selected, recordId: record.id, reason }));
        return label === "Challenge" ? "Challenged. The board reopened what rests on it." : "Answered. Investigate to decide again.";
      });
    };
    $("dialog").showModal();
  };
  return button;
}

function note(text) {
  $("note").textContent = text;
}

/** One action at a time; the result or the problem is shown next to the main button. */
async function run(work) {
  if (busy) return;
  busy = true;
  document.querySelectorAll("button").forEach((button) => { button.disabled = true; });
  note("Working…");
  try {
    note(await work());
  } catch (error) {
    note(error.code ? error.message : "Casebook cannot be reached. Is it running?");
  } finally {
    busy = false;
    document.querySelectorAll("button").forEach((button) => { button.disabled = false; });
  }
}

async function load() {
  const reference = selected;
  try {
    const view = await call("case.get", { reference });
    if (reference !== selected || busy) return;
    // A change that this page did not ask for came from another writer on the board.
    const changed = shown !== "" && shown !== JSON.stringify([selected, null]) && shown !== JSON.stringify([selected, view]);
    show(view);
    if (changed) note(`Another writer changed the board (revision ${view.revision}).`);
  } catch (error) {
    if (reference !== selected || busy) return;
    if (error.code === "NO_CASE") show(null);
    else note(error.code ? error.message : "Casebook cannot be reached. Is it running?");
  }
}

const change = (name, done) => () => run(async () => {
  await call("demo.change", { reference: selected, action: name });
  return `${done} Investigate to see what the case makes of it.`;
});

$("investigate").onclick = () => run(async () => {
  const view = await call("case.investigate", { reference: selected });
  show(view);
  return `Board revision ${view.revision}`;
});
$("fix").onclick = change("FIX", "Fixed in the source systems.");
$("refund").onclick = change("REFUND", "Payment refunded.");
$("reset").onclick = change("RESET", "Order restored.");
$("outage").onclick = () => run(async () => {
  await call("demo.outage", { source: "payment", down: !paymentsDown });
  paymentsDown = !paymentsDown;
  $("outage").setAttribute("aria-pressed", String(paymentsDown));
  $("outage").textContent = paymentsDown ? "Bring payments back" : "Take payments offline";
  return paymentsDown ? "Payments are offline. Investigate to see how the case copes." : "Payments are back. Investigate again in a few seconds.";
});

$("open").onsubmit = (event) => {
  event.preventDefault();
  const reference = $("reference").value.trim();
  if (!cases.some(([known]) => known === reference)) cases.push([reference, "Opened by you"]);
  $("reference").value = "";
  selected = reference;
  shown = "";
  note("");
  showOrders();
  show(null);
  $("investigate").disabled = false;
  load();
};

/** The page fits itself to whatever systems this Casebook is set up with. */
async function start() {
  try {
    ({ systems } = await call("case.about", {}));
  } catch {
    $("verdict").textContent = "Casebook cannot be reached. Reload to try again.";
    return;
  }
  const names = systems.join();
  const isShop = names === "order,payment,stock";
  cases = isShop ? [...SHOP_ORDERS] : names === "booking,invoice" ? [...BOOKINGS] : [];
  selected = isShop ? "ORD-1002" : cases[0]?.[0] ?? "";
  $("question").textContent = `Do the ${list(systems)} systems agree?`;
  $("shop").hidden = !isShop;
  $("investigate").disabled = !selected;
  showOrders();
  show(null);
  if (!selected) $("verdict").textContent = "Open a case to begin";
  else load();
  // Other agents can write to the same board, so the page keeps looking.
  setInterval(() => { if (selected && !busy && !document.hidden) load(); }, 3000);
}
start();
