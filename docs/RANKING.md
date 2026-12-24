# Ranking and measurement contract

## Documents, predicates and scores

The retrieval unit is **package × language**, not package. An English and a French document for the same package may both appear when no language filter is selected. English/French translations are not deduplicated into one result during this experiment.

Eligible documents satisfy the conjunction of the selected language and exact organization ID. `any` language and an empty organization mean no restriction. The Java oracle and Lucene filter implement the same predicate independently; tests and the NumPy reconciler verify membership. Organization filtering is an equality predicate, not a security/authorization boundary.

Both corpus and query vectors are normalized float32 values. The oracle computes `sum(float32_query[i] * float32_doc[i])` with **double accumulation**, then sorts by descending score and ascending document ID. Lucene internally transforms dot product to its nonnegative score representation; returned candidates are reranked using the oracle's raw dot product. BM25 uses language-specific analyzed title/body tokens with a title boost of 2; its score is not a cosine score and cannot be compared numerically with vector scores.

## HNSW route and budgets

The candidate-pool target is Lucene's requested top candidate count, capped at 512. It is **not** a visit counter or a strict work budget. Final output takes the best `k` (1–50) independently rescored candidates.

A separate collector visit limit is available as a controlled fixture. Without a filter, stopping early can leave an incomplete candidate set. With a filter, Lucene may fall back to an exact scan after early termination; the visit limit therefore does **not** bound total query work. Small filters may go directly to exact search. The response explicitly reports the observed route.

`hnsw_visited_vectors` is the sum of actual `KnnCollector.visitedCount()` values. `exact_filter_iterator_visits` counts yielded accepted-document iterator positions in Lucene's exact fallback. These are different operations and are not combined into a made-up visited-node count. They exclude the separate oracle's exhaustive scoring and are not CPU-instruction counts or unique graph nodes across leaves.

## Agreement and ties

Let `D = min(k, eligible_documents)`. Strict agreement is the number of returned IDs in the deterministic exact top-`D`, divided by `D`. If `D = 0`, agreement is **null/undefined**, not 100%.

Boundary-aware agreement uses epsilon `1e-7` around the exact kth score. Documents strictly above that band must still be recovered. Boundary matches earn at most the number of remaining slots. Missing a strictly better document cannot be hidden by retrieving extra tied boundary documents. This handles nearly identical float scores and exact duplicate vectors without rewarding an incomplete result set.

The unit suite includes an adversarial tie case where two boundary ties cannot replace the best result. Reported exact rankings and all agreement values are independently recomputed in Python/NumPy from the retained original float32 shards.

**This is algorithmic vector agreement, not relevance.** Twenty EN/FR query strings are project-authored fixtures. There are no independently judged relevance labels, observed search logs, precision/nDCG claims or business-uplift estimates. BM25 overlap is shown descriptively; BM25 is not declared wrong when it differs from the embedding objective.

## Retained experiment

- 20 fixed query fixtures, including ten English/French topic pairs.
- Five predicates: all documents; query language; language plus Natural Resources Canada; an actual two-document organization; an explicitly nonexistent organization fixture.
- Candidate targets 10, 50, 150; final `k = 10`; normal adaptive visit limit.
- Two warm-ups for each case, then five measured repetitions, serial fixed order.
- Java 21, Lucene 10.3.1, vector incubator API enabled, four active processors, bounded JVM heap. Environment facts accompany the report.
- Exact scoring, Lucene retrieval plus reranking, and BM25 are timed separately. Inference, HTTP, generation verification/open and rendering are excluded.

Raw repeated timings and ranked IDs/scores are in `reports/benchmark.json`. UI median and p95 use linear interpolation over sorted samples. The plotted per-query dots are not independent trials of a population; English/French topics are paired and the corpus itself is a bounded slice. Summary averages are equally weighted across the selected fixture queries. No inferential confidence interval or universal speedup is claimed.

`reports/fresh-process.json` records five fresh JVM launches with the first query and generation verification/open separated. Process wall time includes JVM startup. The operating-system disk cache is not flushed, so these must not be described as true cold-cache/storage measurements.

The benchmark is evidence, not a latency pass/fail gate. CI checks correctness on a fixed every-tenth-package bilingual subset (1,200 actual documents), compared against a retained independently generated NumPy oracle. Graph construction and hardware can affect performance; CI does not require identical milliseconds or bit-identical index files.
