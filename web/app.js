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
  value == null ? "—" : `${(value * 100).toFixed(0)}%`;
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
  $("run").textContent = "Comparing…";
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
    $("run").textContent = "Compare";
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
    : "—";
  $("agreement-detail").textContent =
    mode === "approximate"
      ? `Tie-aware agreement ${percent(current.agreement.tie_aware_recall)}`
      : "Shared IDs · different ranking objective";
  $("eligible").textContent = `${number(current.eligible_documents)} eligible`;
  const lang = { any: "English + French", en: "English", fr: "French" }[
    current.filter.language
  ];
  $("filter-description").textContent =
    `${lang} · ${current.filter.organization || "All departments"}`;
  $("exact-time").textContent = ms(current.timing_ms.exact);
  $("ann-time").textContent = ms(
    mode === "approximate"
      ? current.timing_ms.lucene_plus_rerank
      : current.timing_ms.bm25,
  );
  $("method-description").textContent =
    mode === "approximate"
      ? `${current.candidate_pool_target} candidates · exact rerank`
      : "Language-specific analysis · title boost 2×";
  $("comparison-note").textContent =
    mode === "approximate"
      ? "Agreement measures matching this embedding model’s exact top-k. It does not measure human relevance."
      : "BM25 uses token overlap and language-specific stemming. Its scores and objective differ from vector cosine; overlap is descriptive.";
  $("generation-label").textContent =
    `generation ${current.generation.slice(2, 10)} · epoch ${current.epoch}`;
  $("exact-results").innerHTML = left
    .map((hit, i) => resultRow(hit, i, !rightIds.has(hit.id), "cosine"))
    .join("");
  $("other-results").innerHTML = right
    .map((hit, i) =>
      resultRow(
        hit,
        i,
        !leftIds.has(hit.id),
        mode === "approximate" ? "cosine" : "BM25",
      ),
    )
    .join("");
  const trace = current.trace;
  $("trace").innerHTML =
    `<b>${escapeHtml(trace.route)}</b><div class="trace-grid"><div><span>Observed HNSW visits</span><strong>${number(trace.hnsw_visited_vectors)}</strong></div><div><span>Retained candidates</span><strong>${number(trace.retained_candidates)}</strong></div><div><span>Exact-filter iterator visits</span><strong>${number(trace.exact_filter_iterator_visits)}</strong></div><div><span>Early-terminated collectors</span><strong>${number(trace.early_terminated_collectors)}</strong></div></div><p>${escapeHtml(trace.counter_scope)}. The independent oracle scores all ${number(current.eligible_documents)} eligible vectors. Timings here exclude model inference and HTTP.</p>`;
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
  const score = kind === "cosine" ? hit.score.toFixed(4) : hit.score.toFixed(2);
  const bar =
    kind === "cosine"
      ? Math.max(0, Math.min(100, hit.score * 100))
      : Math.min(100, hit.score * 4);
  return `<li class="rank-row${different ? " different" : ""}" data-id="${escapeHtml(hit.id)}"><span class="rank-index">${index + 1}</span><div><button class="rank-title">${escapeHtml(doc.title)}</button><div class="rank-meta"><span class="lang">${escapeHtml(doc.language)}</span><span>${escapeHtml(doc.organization)}</span></div><div class="rank-score"><span class="score-track"><i data-width="${bar}"></i></span><span>${score} ${kind}</span></div></div></li>`;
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
    `<h2>${escapeHtml(doc.title)}</h2><div class="rank-meta"><span class="lang">${escapeHtml(doc.language)}</span><span>${escapeHtml(doc.organization)}</span></div><p>${escapeHtml(doc.description)}</p><div class="dialog-data">Publisher metadata modified: ${escapeHtml(doc.modified)}<br><span class="mono">${escapeHtml(doc.package_id)}</span><br>Document grain: package × language. The encoder sees at most 128 tokens including prefix and special tokens; this panel shows the complete source description.</div><a class="outline" target="_blank" rel="noreferrer" href="${escapeHtml(doc.url)}">Open publisher record</a>`;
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
      `<line x1="75" y1="${y(tick)}" x2="940" y2="${y(tick)}" stroke="#e0e9e3"/><text x="58" y="${y(tick) + 4}" text-anchor="end" fill="#647a70" font-size="12">${tick * 100}%</text>`,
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
        `<circle cx="${x(pool) + jitter}" cy="${y(row.agreement.tie_aware_recall)}" r="4.5" fill="${row.query_id.endsWith("fr") ? "#b2663b" : "#087e65"}" fill-opacity=".65"><title>${escapeHtml(row.query_id)}: ${percent(row.agreement.tie_aware_recall)}</title></circle>`,
      );
    });
    parts.push(
      `<text x="${x(pool)}" y="252" text-anchor="middle" fill="#15332f" font-size="14">${pool} candidates</text>`,
    );
  }
  if (means.length)
    parts.push(
      `<polyline points="${means.join(" ")}" fill="none" stroke="#15332f" stroke-width="2"/>`,
    );
  else
    parts.push(
      '<text x="500" y="130" text-anchor="middle" fill="#647a70" font-size="18">No eligible documents · recall is undefined</text>',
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
      return `<div><span>${pool} retained candidates target</span><strong>${percent(mean)} mean agreement</strong><b>${ms(quantile(times, 0.5))} median · ${ms(quantile(times, 0.95))} p95</b></div>`;
    })
    .join("");
  $("trial-rows").innerHTML = cases
    .map((row) => {
      const times = row.samples_ms.map((sample) => sample.lucene_plus_rerank);
      return `<tr><td><button data-query="${escapeHtml(row.query_id)}" data-pool="${row.candidate_pool_target}">${escapeHtml(row.query)}</button></td><td>${row.candidate_pool_target}</td><td>${number(row.eligible_documents)}</td><td>${percent(row.agreement.tie_aware_recall)}</td><td>${quantile(times, 0.5).toFixed(2)} / ${quantile(times, 0.95).toFixed(2)} ms</td><td>${number(row.trace.hnsw_visited_vectors)}</td><td>${escapeHtml(row.trace.route)}</td></tr>`;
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
    "publish-source-snapshot": "Source snapshot activated",
    "controlled-fixture": "Controlled update + deletion",
    rollback: "Source snapshot restored",
  };
  const explanations = {
    "publish-source-snapshot":
      "All source documents and vectors validated; Lucene index committed before activation.",
    "controlled-fixture":
      "One title changed and one language document removed in a deliberate test. An old reader retained the original snapshot.",
    rollback:
      "The prior source generation was validated and atomically reactivated. The fixture does not alter source data.",
  };
  const checkNames = {
    interruption_preserves_pointer:
      "Interrupted publication preserves active pointer",
    new_reader_sees_deletion: "New readers observe the deletion",
    new_reader_sees_update: "New readers observe the replacement",
    old_reader_keeps_original: "Held reader keeps its original document set",
    old_reader_still_searches: "Held reader continues to answer queries",
    stale_epoch_rejected: "Stale publisher epoch is rejected",
    rollback_restores_source: "Rollback restores authentic source generation",
  };
  $("history-content").innerHTML =
    `<div class="history-grid"><div><h2>Recorded activation sequence</h2><ol class="timeline">${lifecycle.final_pointer.history.map((event) => `<li><h3>${escapeHtml(names[event.action] || event.action)}</h3><p>Epoch ${event.epoch} · ${escapeHtml(explanations[event.action] || "")}</p><span class="mono">${escapeHtml(event.generation)}</span></li>`).join("")}</ol><p class="footnote">Only the complete active pointer is replaced. Staged or orphaned generations are never selected automatically after a failure. This is a local filesystem atomicity demonstration, not a distributed consensus protocol.</p></div><div><h2>Executed lifecycle checks</h2><ul class="check-list">${Object.entries(
      lifecycle.checks,
    )
      .map(
        ([key, value]) =>
          `<li>${escapeHtml(checkNames[key] || key)}<span>${value ? "PASS" : "FAIL"}</span></li>`,
      )
      .join(
        "",
      )}</ul><p class="footnote">${escapeHtml(lifecycle.fixture_notice)}. Recorded ${escapeHtml(lifecycle.recorded_utc)}.</p></div></div>`;
}

function renderSource() {
  const source = metadata.source,
    corpus = metadata.corpus,
    vectors = metadata.vectors;
  $("source-content").innerHTML =
    `<div class="source-grid"><div><div class="source-block"><h2>Package to search document</h2><div class="data-flow"><div class="data-step"><div><b>Matching licensed catalogue packages</b><span>Official API count during the two-pass extraction</span></div><strong>${number(source.matching_source_packages)}</strong></div><div class="data-step"><div><b>Frozen package slice</b><span>First ${number(source.limit)} packages in ascending UUID order</span></div><strong>${number(source.selected_packages)}</strong></div><div class="data-step"><div><b>Language documents</b><span>${number(corpus.languages.en)} English + ${number(corpus.languages.fr)} French; no copied translations</span></div><strong>${number(corpus.documents)}</strong></div><div class="data-step"><div><b>Local E5 embeddings</b><span>384 dimensions · normalized float32 · ONNX CPU</span></div><strong>${number(vectors.documents)}</strong></div></div></div><div class="source-block"><h2>Scope and attribution</h2><p>This is a bounded slice of catalogue metadata, not a representative sample or a complete catalogue. The underlying linked datasets were not downloaded. Every accepted package carries <span class="mono">ca-ogl-lgo</span>.</p><p>Contains information licensed under the <a href="https://open.canada.ca/en/open-government-licence-canada" target="_blank" rel="noreferrer">Open Government Licence – Canada</a>.</p><p>Query text, constrained visit limits and lifecycle changes are project-authored test fixtures. There are no human relevance labels and no measured business impact.</p></div></div><div><div class="source-block"><h2>Retrieval and integrity</h2><p>All ${source.pages.length} frozen pages matched a second complete selected-record pass, including content and order. The source count stayed unchanged. This detects observed changes during extraction; CKAN does not provide a transactional snapshot guarantee.</p><dl class="hash-list"><dt>Retrieved UTC</dt><dd>${escapeHtml(source.retrieval_started_utc)}<br>${escapeHtml(source.retrieval_finished_utc)}</dd><dt>Selected package IDs SHA-256</dt><dd>${escapeHtml(source.selected_ids_sha256)}</dd><dt>Corpus manifest SHA-256</dt><dd>${escapeHtml(vectors.corpus_manifest_sha256)}</dd><dt>Pinned E5 revision</dt><dd>${escapeHtml(vectors.revision)}</dd></dl></div><div class="source-block"><h2>What the encoder actually saw</h2><p><b>${number(vectors.token_counts.passages_truncated)} of ${number(vectors.documents)}</b> passages exceed the 128-token cap. Long descriptions are truncated after adding the <span class="mono">passage:</span> prefix. Queries use <span class="mono">query:</span>, including French.</p><p>Masked mean pooling and L2 normalization. Full-precision model, ${vectors.backend.intra_op_threads} CPU threads, ${number(vectors.backend.session_runs)} observed inference calls. Maximum vector norm error: ${vectors.maximum_norm_error.toExponential(2)}.</p><a href="https://huggingface.co/intfloat/multilingual-e5-small" target="_blank" rel="noreferrer">MIT-licensed multilingual-e5-small model card</a><p class="footnote">Raw pages, manifests, vector shards and benchmark outputs are retained in the repository. Large model weights and generated indexes are rehydratable and excluded from Git.</p></div></div></div>`;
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
    '<option value="fixture-no-such-organization">Empty filter · controlled fixture</option>';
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
    ? "View execution trace"
    : "Hide execution trace";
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
