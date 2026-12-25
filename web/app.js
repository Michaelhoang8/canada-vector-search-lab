"use strict";
const $ = (id) => document.getElementById(id);
const escapeHtml = (value) =>
  String(value ?? "").replace(
    /[&<>"']/g,
    (c) =>
      ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[
        c
      ],
  );
const number = (value) => Number(value).toLocaleString("en-CA");
const ms = (value) => `${Number(value).toFixed(2)} ms`;
const percent = (value) =>
  value == null ? "none" : `${(value * 100).toFixed(0)}%`;
const ROUTES = {
  HNSW: "It asked around",
  "HNSW then exact fallback": "It asked around, gave up, and checked the rest",
  "Exact filtered scan": "There were so few that it checked them all",
  "Empty filter": "There was nothing to look in",
};
let metadata, current, benchmark, lifecycle;
let activeRequest;

async function getJson(url, options) {
  const response = await fetch(url, options);
  const body = await response.json();
  if (!response.ok)
    throw new Error(body.error || `Request failed (${response.status})`);
  return body;
}

function setControls(open) {
  $("controls").hidden = !open;
  $("controls-toggle").setAttribute("aria-expanded", String(open));
  requestAnimationFrame(drawConnections);
}

async function compare() {
  if (activeRequest) activeRequest.abort();
  activeRequest = new AbortController();
  $("run").disabled = true;
  $("run").textContent = "Searching";
  $("error").hidden = true;
  const body = {
    query_id: $("query").value,
    language: $("language").value,
    organization: $("organization").value,
    k: Number($("k").value),
    candidates: Number($("candidates").value),
    visit_limit: Number($("visit-limit").value),
  };
  try {
    current = await getJson("/api/search", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
      signal: activeRequest.signal,
    });
    renderComparison();
  } catch (error) {
    if (error.name !== "AbortError") {
      $("error").textContent = error.message;
      $("error").hidden = false;
    }
  } finally {
    $("run").disabled = false;
    $("run").textContent = "Search";
  }
}

function renderComparison() {
  if (!current) return;
  const mode = $("comparison-mode").value;
  const left = current.exact;
  const right = current[mode];
  const leftIds = new Set(left.map((hit) => hit.id));
  const rightIds = new Set(right.map((hit) => hit.id));
  const overlap = left.filter((hit) => rightIds.has(hit.id)).length;
  $("agreement").textContent = current.recall_denominator
    ? `${overlap}/${current.recall_denominator}`
    : "0";
  $("agreement-detail").textContent =
    mode === "approximate"
      ? current.recall_denominator
        ? overlap === current.recall_denominator
          ? "The quick way found them all"
          : "The quick way missed some"
        : "There was nothing to find"
      : "Found both ways";
  $("eligible").textContent =
    `${number(current.eligible_documents)} pages to look in.`;
  const lang = { any: "English and French", en: "English", fr: "French" }[
    current.filter.language
  ];
  $("filter-description").textContent =
    ` ${lang}, ${current.filter.organization || "all departments"}.`;
  $("exact-time").textContent = ms(current.timing_ms.exact);
  $("ann-time").textContent = ms(
    mode === "approximate"
      ? current.timing_ms.lucene_plus_rerank
      : current.timing_ms.bm25,
  );
  $("other-name").textContent =
    mode === "approximate" ? "The quick way" : "The old way";
  $("method-description").textContent =
    mode === "approximate"
      ? `Asks around, with ${current.candidate_pool_target} places open`
      : "Counts the words that match";
  $("comparison-note").textContent =
    mode === "approximate"
      ? "“Right” here means the same pages the sure way found. That’s the closest in meaning according to a language model, and it isn’t always what a person would pick."
      : "Matching words can’t see that two different words mean the same thing, or find a French page from an English question.";
  $("exact-results").innerHTML = left
    .map((hit, i) => resultRow(hit, i, !rightIds.has(hit.id), "close"))
    .join("");
  $("other-results").innerHTML = right
    .map((hit, i) =>
      resultRow(
        hit,
        i,
        !leftIds.has(hit.id),
        mode === "approximate" ? "close" : "words",
      ),
    )
    .join("");
  const trace = current.trace;
  $("trace").innerHTML =
    `<b>${escapeHtml(ROUTES[trace.route] || trace.route)}</b><p>It asked ${number(trace.hnsw_visited_vectors)} pages on the way, and kept the best ${number(trace.retained_candidates)}.${trace.exact_filter_iterator_visits ? ` Then it checked ${number(trace.exact_filter_iterator_visits)} one by one.` : ""} The sure way checked all ${number(current.eligible_documents)}.</p>`;
  for (const element of document.querySelectorAll(".rank-row")) {
    element
      .querySelector("button")
      .addEventListener("click", () => showDocument(element.dataset.id));
    element.addEventListener("mouseenter", () => highlight(element.dataset.id));
    element.addEventListener("mouseleave", () => highlight(null));
    element.addEventListener("focusin", () => highlight(element.dataset.id));
    element.addEventListener("focusout", () => highlight(null));
  }
  requestAnimationFrame(drawConnections);
}

function resultRow(hit, index, different, kind) {
  const doc = hit.document;
  const score = kind === "close" ? hit.score.toFixed(4) : hit.score.toFixed(2);
  const bar =
    kind === "close"
      ? Math.max(0, Math.min(100, hit.score * 100))
      : Math.min(100, hit.score * 4);
  return `<li class="rank-row${different ? " different" : ""}" data-id="${escapeHtml(hit.id)}"><span class="rank-index">${index + 1}</span><div><button class="rank-title">${escapeHtml(doc.title)}</button><div class="rank-meta"><span class="lang">${escapeHtml(doc.language)}</span><span>${escapeHtml(doc.organization)}</span></div><div class="rank-score"><span class="score-track"><i data-width="${bar}"></i></span><span>${score}</span></div></div></li>`;
}

function drawConnections() {
  if (!current || !$("compare").classList.contains("active")) return;
  const svg = $("rank-lines");
  const area = svg.getBoundingClientRect();
  if (!area.width) return;
  const mode = $("comparison-mode").value;
  const left = [...$("exact-results").children];
  const right = [...$("other-results").children];
  const paths = [];
  for (const [i, row] of left.entries()) {
    const j = right.findIndex((other) => other.dataset.id === row.dataset.id);
    if (j < 0) continue;
    const y1 = row.getBoundingClientRect().top - area.top + 50;
    const y2 = right[j].getBoundingClientRect().top - area.top + 50;
    const w = area.width;
    paths.push(
      `<path data-id="${escapeHtml(row.dataset.id)}" class="rank-line${i !== j ? " moved" : ""}" d="M 6 ${y1} C ${w * 0.6} ${y1}, ${w * 0.4} ${y2}, ${w - 6} ${y2}"/>`,
    );
  }
  svg.innerHTML = paths.join("");
  for (const bar of document.querySelectorAll("[data-width]"))
    bar.style.width = `${bar.dataset.width}%`;
}

function highlight(id) {
  for (const node of document.querySelectorAll(".rank-row,.rank-line"))
    node.classList.toggle("hovered", Boolean(id) && node.dataset.id === id);
}

function showDocument(id) {
  const hit = [
    ...current.exact,
    ...current.approximate,
    ...current.lexical,
  ].find((row) => row.id === id);
  const doc = hit.document;
  $("document-content").innerHTML =
    `<h2>${escapeHtml(doc.title)}</h2><div class="rank-meta"><span class="lang">${escapeHtml(doc.language)}</span><span>${escapeHtml(doc.organization)}</span></div><p>${escapeHtml(doc.description)}</p><p>Last changed ${escapeHtml(doc.modified.slice(0, 10))}. The language model read only the first 128 tokens, title included. This is all of it.</p><a class="outline" target="_blank" rel="noreferrer" href="${escapeHtml(doc.url)}">See it on open.canada.ca</a>`;
  $("document-dialog").showModal();
}

async function switchView(view) {
  for (const button of document.querySelectorAll(".tab"))
    button.classList.toggle("active", button.dataset.view === view);
  for (const section of document.querySelectorAll(".view"))
    section.classList.toggle("active", section.id === view);
  if (view === "trials") {
    benchmark ||= await getJson("/api/benchmark");
    renderTrials();
  } else if (view === "history") {
    lifecycle ||= await getJson("/api/lifecycle");
    renderHistory();
  } else if (view === "source") renderSource();
  else requestAnimationFrame(drawConnections);
}

function quantile(values, fraction) {
  const ordered = [...values].sort((a, b) => a - b);
  const p = (ordered.length - 1) * fraction;
  const lower = Math.floor(p);
  return (
    ordered[lower] + (ordered[Math.ceil(p)] - ordered[lower]) * (p - lower)
  );
}

function renderTrials() {
  const scenario = $("trial-scenario").value;
  const cases = benchmark.cases.filter((row) => row.scenario === scenario);
  const pools = [10, 50, 150];
  const x = (pool) => ({ 10: 175, 50: 495, 150: 815 })[pool];
  const y = (value) => 220 - value * 175;
  const parts = [];
  for (const tick of [0, 0.25, 0.5, 0.75, 1]) {
    parts.push(
      `<line x1="75" y1="${y(tick)}" x2="940" y2="${y(tick)}" stroke="#16213d33"/><text x="58" y="${y(tick) + 4}" text-anchor="end" fill="#16213d" font-size="16">${tick * 100}%</text>`,
    );
  }
  const means = [];
  for (const pool of pools) {
    const group = cases.filter((row) => row.candidate_pool_target === pool);
    const values = group
      .map((row) => row.agreement.tie_aware_recall)
      .filter((value) => value != null);
    const mean = values.length
      ? values.reduce((a, b) => a + b, 0) / values.length
      : null;
    if (mean != null) means.push(`${x(pool)},${y(mean)}`);
    group.forEach((row, i) => {
      if (row.agreement.tie_aware_recall == null) return;
      const jitter = ((i % 10) - 4.5) * 8;
      parts.push(
        `<circle cx="${x(pool) + jitter}" cy="${y(row.agreement.tie_aware_recall)}" r="7" fill="${row.query_id.endsWith("fr") ? "#ff4b22" : "#2f7fc1"}" fill-opacity=".65"><title>${escapeHtml(row.query_id)}: ${percent(row.agreement.tie_aware_recall)}</title></circle>`,
      );
    });
    parts.push(
      `<text x="${x(pool)}" y="252" text-anchor="middle" fill="#16213d" font-size="17">${pool} places open</text>`,
    );
  }
  if (means.length)
    parts.push(
      `<polyline points="${means.join(" ")}" fill="none" stroke="#16213d" stroke-width="2"/>`,
    );
  else
    parts.push(
      '<text x="500" y="130" text-anchor="middle" fill="#16213d" font-size="18">Nothing to find, so there’s no score</text>',
    );
  $("recall-chart").innerHTML = parts.join("");
  $("trial-summary").innerHTML = pools
    .map((pool) => {
      const group = cases.filter((row) => row.candidate_pool_target === pool);
      const valid = group
        .map((row) => row.agreement.tie_aware_recall)
        .filter((value) => value != null);
      const mean = valid.length
        ? valid.reduce((a, b) => a + b, 0) / valid.length
        : null;
      const times = group.flatMap((row) =>
        row.samples_ms.map((sample) => sample.lucene_plus_rerank),
      );
      return `<div><span>${pool} places open</span><strong>${percent(mean)}</strong><b>${mean == null ? "" : `found, in ${ms(quantile(times, 0.5))}`}</b></div>`;
    })
    .join("");
  $("trial-rows").innerHTML = cases
    .map((row) => {
      const times = row.samples_ms.map((sample) => sample.lucene_plus_rerank);
      return `<tr><td><button data-query="${escapeHtml(row.query_id)}" data-pool="${row.candidate_pool_target}">${escapeHtml(row.query)}</button></td><td>${row.candidate_pool_target}</td><td>${number(row.eligible_documents)}</td><td>${percent(row.agreement.tie_aware_recall)}</td><td>${quantile(times, 0.5).toFixed(2)} / ${quantile(times, 0.95).toFixed(2)} ms</td><td>${number(row.trace.hnsw_visited_vectors)}</td><td>${escapeHtml(ROUTES[row.trace.route] || row.trace.route)}</td></tr>`;
    })
    .join("");
  for (const button of $("trial-rows").querySelectorAll("button"))
    button.addEventListener("click", async () => {
      const row = cases.find(
        (c) =>
          c.query_id === button.dataset.query &&
          c.candidate_pool_target === Number(button.dataset.pool),
      );
      $("query").value = row.query_id;
      $("language").value = row.filter.language;
      $("organization").value = row.filter.organization;
      $("k").value = "10";
      $("candidates").value = String(row.candidate_pool_target);
      $("visit-limit").value = "2147483647";
      await switchView("compare");
      await compare();
      window.scrollTo({ top: 0, behavior: "smooth" });
    });
}

function renderHistory() {
  const names = {
    "publish-source-snapshot": "The first list goes live",
    "controlled-fixture": "One page changed, one removed",
    rollback: "Back to the first list",
  };
  const explanations = {
    "publish-source-snapshot":
      "Every page was checked before anyone could see it.",
    "controlled-fixture":
      "This was deliberate, to test it. Someone already searching kept seeing the old list.",
    rollback: "The first list was checked again and swapped back in.",
  };
  const checkNames = {
    interruption_preserves_pointer: "Killed halfway, the old list stays up",
    new_reader_sees_deletion: "New searches don’t see the removed page",
    new_reader_sees_update: "New searches see the changed one",
    old_reader_keeps_original: "A search under way keeps its list",
    old_reader_still_searches: "And it still works",
    stale_epoch_rejected:
      "Someone with an out-of-date copy can’t overwrite a newer one",
    rollback_restores_source: "Going back really does go back",
  };
  $("history-content").innerHTML =
    `<div class="two"><div class="card"><h2>What happened</h2><ol class="timeline">${lifecycle.final_pointer.history.map((event) => `<li><h3>${escapeHtml(names[event.action] || event.action)}</h3><p>${escapeHtml(explanations[event.action] || "")}</p></li>`).join("")}</ol></div><div class="card"><h2>What was checked</h2><ul class="check-list">${Object.entries(
      lifecycle.checks,
    )
      .map(
        ([key, value]) =>
          `<li class="${value ? "" : "bad"}">${escapeHtml(checkNames[key] || key)}${value ? "" : " (went wrong)"}</li>`,
      )
      .join("")}</ul></div></div>`;
}

function renderSource() {
  const source = metadata.source,
    corpus = metadata.corpus,
    vectors = metadata.vectors;
  $("source-content").innerHTML =
    `<div class="two"><div class="card"><h2>What’s in it</h2><ul class="numbers"><li><b>${number(source.matching_source_packages)}</b> datasets matched on the site</li><li><b>${number(source.selected_packages)}</b> were taken: the first ones, in order of ID</li><li><b>${number(corpus.documents)}</b> pages, because each has an English one and a French one</li></ul><p>So it’s a slice, not a representative sample.</p><p><a href="https://open.canada.ca/" target="_blank" rel="noreferrer">open.canada.ca</a></p></div><div class="card"><h2>What the model read</h2><p>A language model turns each page into ${number(vectors.dimensions)} numbers, so that pages about the same thing come out close together. It ran on an ordinary computer, with nothing sent anywhere.</p><p>It stops reading after 128 tokens, so it only saw the start of ${number(vectors.token_counts.passages_truncated)} of them.</p><p>Everything was downloaded twice, and both copies matched. Fingerprint of the list: <span class="hash">${escapeHtml(source.selected_ids_sha256)}</span></p></div></div>`;
}

async function initialize() {
  metadata = await getJson("/api/meta");
  $("corpus-count").textContent = number(metadata.corpus.documents);
  $("query").innerHTML = metadata.queries
    .map(
      (query) =>
        `<option value="${escapeHtml(query.id)}">${escapeHtml(query.text)}</option>`,
    )
    .join("");
  const organizations = Object.entries(metadata.corpus.organizations).sort(
    (a, b) => b[1] - a[1],
  );
  $("organization").innerHTML +=
    organizations
      .map(
        ([name, count]) =>
          `<option value="${escapeHtml(name)}">${escapeHtml(name)} (${number(count)})</option>`,
      )
      .join("") +
    '<option value="fixture-no-such-organization">None (to test it)</option>';
  $("candidates").value = "10";
  await compare();
}

$("controls-toggle").addEventListener("click", () =>
  setControls($("controls").hidden),
);
$("controls-close").addEventListener("click", () => setControls(false));
$("run").addEventListener("click", compare);
$("apply").addEventListener("click", async () => {
  if (window.innerWidth < 760) setControls(false);
  await compare();
});
$("query").addEventListener("change", compare);
$("comparison-mode").addEventListener("change", renderComparison);
$("k").addEventListener("change", () => {
  if (Number($("candidates").value) < Number($("k").value))
    $("candidates").value = "50";
});
$("trace-toggle").addEventListener("click", () => {
  $("trace").hidden = !$("trace").hidden;
  $("trace-toggle").setAttribute("aria-expanded", String(!$("trace").hidden));
  $("trace-toggle").textContent = $("trace").hidden
    ? "How it got there"
    : "Hide that";
});
$("dialog-close").addEventListener("click", () => $("document-dialog").close());
$("document-dialog").addEventListener("click", (event) => {
  if (event.target === $("document-dialog")) $("document-dialog").close();
});
for (const button of document.querySelectorAll(".tab"))
  button.addEventListener("click", () =>
    switchView(button.dataset.view).catch((error) => {
      $("error").textContent = error.message;
      $("error").hidden = false;
    }),
  );
$("trial-scenario").addEventListener("change", renderTrials);
window.addEventListener("resize", drawConnections);
initialize().catch((error) => {
  $("error").textContent = error.message;
  $("error").hidden = false;
});
