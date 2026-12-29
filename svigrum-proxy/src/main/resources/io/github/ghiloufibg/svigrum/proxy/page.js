"use strict";

const SVG = "http://www.w3.org/2000/svg";
const byId = (id) => document.getElementById(id);
const whole = new Intl.NumberFormat("en");
const compact = new Intl.NumberFormat("en", { notation: "compact", maximumFractionDigits: 1 });

const money = (value) =>
  (value < 0 ? "-" : "") +
  "$" +
  Math.abs(value).toLocaleString("en", {
    minimumFractionDigits: 2,
    maximumFractionDigits: Math.abs(value) < 1 && value !== 0 ? 4 : 2,
  });
const percent = (part, all) => (all === 0 ? "0%" : ((100 * part) / all).toFixed(1) + "%");

function element(name, text, attributes = {}) {
  const made = document.createElement(name);
  if (text !== undefined) {
    made.textContent = text;
  }
  Object.entries(attributes).forEach(([key, value]) => made.setAttribute(key, value));
  return made;
}

function shape(name, attributes, text) {
  const made = document.createElementNS(SVG, name);
  Object.entries(attributes).forEach(([key, value]) => made.setAttribute(key, value));
  if (text !== undefined) {
    made.textContent = text;
  }
  return made;
}

function tile(label, value, note) {
  const made = element("div", undefined, { class: "tile" });
  made.append(element("span", label), element("strong", value), element("small", note));
  return made;
}

function table(first, groups) {
  const made = element("table");
  const head = element("tr");
  [first, "Requests", "Input tokens", "Left out", "Share", "Cost", "Money saved"].forEach((name) =>
    head.append(element("th", name, { scope: "col" })),
  );
  const top = element("thead");
  top.append(head);
  const body = element("tbody");
  groups.forEach(([name, sums]) => {
    const row = element("tr");
    const isPriced = sums.requests_without_price < sums.requests;
    [
      name,
      whole.format(sums.requests),
      whole.format(sums.input_tokens),
      whole.format(sums.input_tokens_saved),
      percent(sums.input_tokens_saved, sums.input_tokens),
      isPriced ? money(sums.cost_usd) : "unknown",
      isPriced ? money(sums.saved_usd) : "unknown",
    ].forEach((text) => row.append(element("td", text)));
    body.append(row);
  });
  made.append(top, body);
  return made;
}

/** All days of the period up to today, also those without requests. */
function days(byDay, count) {
  const found = [];
  const day = new Date();
  day.setHours(12, 0, 0, 0);
  for (let i = 0; i < count; i++) {
    const name = [
      day.getFullYear(),
      String(day.getMonth() + 1).padStart(2, "0"),
      String(day.getDate()).padStart(2, "0"),
    ].join("-");
    const sums = byDay[name];
    found.unshift({
      name,
      requests: sums ? sums.requests : 0,
      saved: sums ? Math.max(0, sums.input_tokens_saved) : 0,
      sent: sums ? sums.input_tokens - sums.input_tokens_saved : 0,
    });
    day.setDate(day.getDate() - 1);
  }
  const start = found.findIndex((entry) => entry.requests > 0);
  // A short history should not drown in empty days, but a single column says little.
  return found.slice(Math.min(Math.max(start, 0), Math.max(0, count - 7)));
}

function step(largest) {
  const rough = largest / 4;
  const power = 10 ** Math.floor(Math.log10(rough));
  return [1, 2, 5, 10].map((factor) => factor * power).find((size) => size >= rough);
}

/** A column with a rounded top. */
function column(x, y, width, height, radius) {
  const r = Math.min(radius, height, width / 2);
  return `M${x},${y + height}V${y + r}Q${x},${y} ${x + r},${y}H${x + width - r}Q${x + width},${y} ${x + width},${y + r}V${y + height}Z`;
}

function chart(entries) {
  const width = 940;
  const height = 260;
  const left = 52;
  const bottom = 24;
  const plot = height - bottom - 10;
  const largest = Math.max(1, ...entries.map((entry) => entry.sent + entry.saved));
  const size = step(largest);
  const top = size * Math.ceil(largest / size);
  const at = (value) => 10 + plot * (1 - value / top);
  const made = shape("svg", {
    viewBox: `0 0 ${width} ${height}`,
    role: "group",
    "aria-label": "Input tokens per day, sent and left out",
  });
  for (let value = 0; value <= top; value += size) {
    made.append(
      shape("line", { x1: left, x2: width, y1: at(value), y2: at(value) }),
      shape("text", { x: left - 8, y: at(value) + 4, "text-anchor": "end" }, compact.format(value)),
    );
  }
  const slot = (width - left) / entries.length;
  const thick = Math.max(1, Math.min(24, slot * 0.7));
  const every = Math.ceil(entries.length / 8);
  entries.forEach((entry, i) => {
    const x = left + slot * i + (slot - thick) / 2;
    const sentTop = at(entry.sent);
    const gap = entry.sent > 0 && entry.saved > 0 ? 2 : 0;
    if (entry.sent > 0) {
      made.append(
        shape("path", {
          class: "sent",
          d: column(x, sentTop, thick, at(0) - sentTop, entry.saved > 0 ? 0 : 4),
        }),
      );
    }
    const savedTop = at(entry.sent + entry.saved);
    if (sentTop - gap - savedTop > 0) {
      made.append(
        shape("path", { class: "saved", d: column(x, savedTop, thick, sentTop - gap - savedTop, 4) }),
      );
    }
    if ((entries.length - 1 - i) % every === 0) {
      made.append(
        shape(
          "text",
          { x: left + slot * (i + 0.5), y: height - 4, "text-anchor": i === entries.length - 1 ? "end" : "middle" },
          entry.name.slice(5),
        ),
      );
    }
    const text =
      `${entry.name}\nSent: ${whole.format(entry.sent)}\nLeft out: ${whole.format(entry.saved)}` +
      ` (${percent(entry.saved, entry.sent + entry.saved)})\nRequests: ${whole.format(entry.requests)}`;
    const hit = shape("rect", {
      class: "hit",
      x: left + slot * i,
      y: 0,
      width: slot,
      height: height - bottom,
      tabindex: 0,
      role: "img",
      "aria-label": text.replaceAll("\n", ", "),
    });
    const show = () => tooltip(hit, text);
    hit.addEventListener("pointerenter", show);
    hit.addEventListener("focus", show);
    hit.addEventListener("pointerleave", hide);
    hit.addEventListener("blur", hide);
    made.append(hit);
  });
  return made;
}

function tooltip(target, text) {
  const box = byId("tooltip");
  box.textContent = text;
  box.hidden = false;
  const place = target.getBoundingClientRect();
  const wanted = place.left + place.width / 2 + 12;
  const right = wanted + box.offsetWidth < window.innerWidth;
  box.style.left = `${right ? wanted : Math.max(8, place.left - box.offsetWidth - 4)}px`;
  box.style.top = `${place.top + 12}px`;
}

function hide() {
  byId("tooltip").hidden = true;
}

const largestFirst = (groups) =>
  Object.entries(groups).sort(([, a], [, b]) => b.input_tokens_saved - a.input_tokens_saved);

let latest = 0;

async function load(count) {
  const mine = ++latest;
  let data;
  try {
    const response = await fetch(`/dashboard/data?days=${count}`);
    if (!response.ok) {
      throw new Error();
    }
    data = await response.json();
  } catch {
    byId("message").textContent = "The proxy does not answer. It may have been stopped.";
    byId("message").hidden = false;
    return;
  }
  if (mine !== latest) {
    return;
  }
  const total = data.total;
  byId("message").textContent = `Nothing recorded in the last ${count} days.`;
  byId("message").hidden = total.requests > 0;
  byId("content").hidden = total.requests === 0;
  if (total.requests === 0) {
    return;
  }
  const isPriced = total.requests_without_price < total.requests;
  byId("tiles").replaceChildren(
    tile(
      "Input tokens left out",
      compact.format(total.input_tokens_saved),
      `${percent(total.input_tokens_saved, total.input_tokens)} of ${compact.format(total.input_tokens)}`,
    ),
    tile(
      "New input left out",
      percent(total.new_input_tokens_saved, total.new_input_tokens),
      "counting tokens when first sent",
    ),
    tile("Money saved", isPriced ? money(total.saved_usd) : "unknown", "at list prices"),
    tile(
      "Cost",
      isPriced ? money(total.cost_usd) : "unknown",
      `${whole.format(total.requests)} requests`,
    ),
  );
  byId("chart").replaceChildren(chart(days(data.by_day, count)));
  byId("days").replaceChildren(table("Day", Object.entries(data.by_day).reverse()));
  byId("projects").replaceChildren(table("Project", largestFirst(data.by_project)));
  byId("models").replaceChildren(table("Model", largestFirst(data.by_model)));
  byId("unpriced").textContent =
    total.requests_without_price === 0
      ? ""
      : `No price is known for ${whole.format(total.requests_without_price)} requests.`;
}

document.querySelectorAll("button[data-days]").forEach((button) =>
  button.addEventListener("click", () => {
    document.querySelectorAll("button[data-days]").forEach((other) => {
      other.setAttribute("aria-pressed", String(other === button));
    });
    load(Number(button.dataset.days));
  }),
);
load(30);

// The state of the proxy, the time of the last update, and the choice of theme.
async function refreshState() {
  try {
    const response = await fetch("/health");
    const state = await response.json();
    byId("version").textContent = state.version ? `v${state.version}` : "";
    const healthy = state.status === "healthy";
    byId("status").textContent = healthy ? "Healthy" : String(state.status || "Unknown");
    byId("dot").className = healthy ? "dot ok" : "dot bad";
  } catch (error) {
    byId("status").textContent = "Unreachable";
    byId("dot").className = "dot bad";
  }
  byId("updated").textContent = `Updated ${new Date().toLocaleTimeString()}`;
}
refreshState();
setInterval(refreshState, 30000);

const root = document.documentElement;
const saved = localStorage.getItem("svigrum-theme");
if (saved === "light" || saved === "dark") root.dataset.theme = saved;
byId("theme").addEventListener("click", () => {
  const dark = root.dataset.theme
    ? root.dataset.theme === "dark"
    : matchMedia("(prefers-color-scheme: dark)").matches;
  root.dataset.theme = dark ? "light" : "dark";
  localStorage.setItem("svigrum-theme", root.dataset.theme);
});
