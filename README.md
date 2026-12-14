# Canada Vector Search Lab

A Java/Lucene search-engine laboratory over **12,000 real bilingual Government of Canada catalogue documents**. It compares HNSW retrieval with an independently implemented exhaustive vector ranking and a BM25 lexical baseline, then makes the differences inspectable query by query.

![Exact vector search and Lucene HNSW side by side for the same query](docs/screenshots/readme-hero.png)

<sub>[Full screen](docs/screenshots/comparison.png)</sub>

The project was scoped against Elastic’s Canadian **Senior Software Developer — Vector Search — Elasticsearch** opening. That is a **stretch technical reference**, not a claim to meet the role’s seniority or to have contributed to Elasticsearch. [Verified job mapping](docs/job-source.json).

## What is implemented

- **Search internals:** an instrumented Lucene query records actual HNSW collector visits, early termination and adaptive exact fallback. An independent Java float64-accumulated top-k oracle checks the same eligible document set; a separate NumPy implementation reconciles the results.
- **Real local embeddings:** pinned MIT-licensed multilingual E5, full-precision ONNX CPU inference, four threads, explicit query/passage prefixes, masked mean pooling and normalization. The model actually encoded all 12,000 documents; weights are rehydratable, not committed.
- **Ranking contracts:** language and department predicates, deterministic ID tie-breaking, strict and boundary-tie-aware agreement, correct `min(k, eligible)` denominators, and undefined recall for empty filters.
- **Index lifecycle:** immutable generations, real copy-on-write Lucene updates/deletes, validated atomic activation, optimistic epochs, process locks, rollback and leased readers that keep their original generation. Fault fixtures cannot silently replace the source snapshot.
- **Review interface:** paired ranked lists with shared-result connectors, source document inspection, BM25 comparison, filter controls, execution traces, repeated-trial plots and a recorded activation sequence.

This measures **agreement with exact embedding retrieval**, not human relevance. No production traffic, employer system, business uplift or distributed-scale claim is made.

## Measured result

The retained experiment uses 20 project-authored bilingual queries, five filter scenarios, three candidate-pool sizes and five warm repetitions: **300 cases / 1,500 measured trials**. On the unfiltered corpus:

| Lucene candidate pool target | Mean strict exact top-10 agreement | Median Lucene retrieval + rerank |
| --- | ---: | ---: |
| 10 | 82% | 0.20 ms |
| 50 | 98% | 0.46 ms |
| 150 | 100% | 1.16 ms |

These are descriptive timings on one shared Windows host, excluding model inference, HTTP and artifact verification. Pool size is **not** a graph-node visit budget. A French transport query has **0/10** strict agreement at pool 10; the poor case remains in the evidence. Five separately recorded fresh-JVM trials are explicitly **not cold-storage trials**: operating-system caches were not flushed.

The independent NumPy oracle reconciled all 300 exact rankings, eligible counts, denominators and agreement metrics. Maximum score difference from the Java oracle was **1.33 × 10⁻¹⁵**. [Benchmark methodology](docs/RANKING.md) · [Raw trials](reports/benchmark.json) · [Independent reconciliation](reports/independent-reference.json).

![Repeated query agreement by candidate pool](docs/screenshots/repeated-trials.png)

## Run locally

Requires **Java 21** and **Python 3.13**. The review application uses committed, verified document/vector shards, so running it does **not** download model weights or call an inference API.

```sh
python scripts/run.py package
python scripts/run.py build
python scripts/run.py serve --port 8841
```

Open **http://127.0.0.1:8841**. The helper downloads checksum-pinned Maven 3.9.11 only if Maven is unavailable; the first package build resolves pinned Maven dependencies. The server launches an immutable JAR copy so a later build cannot invalidate its lazily loaded classes.

The browser offers the 20 retained evaluation queries. To encode arbitrary new text with the pinned local model:

```sh
python -m pip install -r requirements.txt
python scripts/embed.py download
python scripts/query.py "freshwater quality monitoring" --output runtime/query.json
python scripts/run.py search --vector-file runtime/query.json
```

The optional model download is approximately **487 MB** including tokenizer/configuration files. No paid API or GPU is required. See [runbook](docs/RUNBOOK.md) for refresh, benchmark, verification and recovery commands.

## Data and model provenance

The publisher’s filtered catalogue contained **36,314 packages** at extraction. This project freezes the **first 6,000 packages in ascending UUID order**, limited to `license_id:ca-ogl-lgo`. Both original English and French title/description fields were available for all selected packages, giving **12,000 package × language documents**. It is a bounded slice, **not a representative sample or the complete catalogue**. Underlying dataset resources are not downloaded.

All 12 selected pages were fetched twice and matched in content and order with an unchanged source count. Exact compressed responses, source URLs, retrieval times, hashes and derivation manifests are included. The API does not offer a transactional snapshot guarantee.

The encoder uses a deliberately bounded **128-token cap**: **5,059 of 12,000 descriptions are truncated** after the title/prefix are added. That limitation is visible in the UI and retained inference report. [Full provenance](docs/PROVENANCE.md) · [Model lock](config/model-lock.json) · [Executed model checks](reports/model-validation.json).

**Contains information licensed under the Open Government Licence – Canada.** Software is MIT; publisher data and third-party model/dependency licences remain separate. [Third-party notices](THIRD_PARTY_NOTICES.md).

## Verification and review evidence

```sh
python -m pip install -r requirements.txt
python -m pytest -q
python scripts/run.py test
python scripts/corpus.py verify
python scripts/reference.py reconcile
```

The Java suite covers exact/tied/filter behavior, a real 1,200-document bilingual E5 subset, observed HNSW work, forced exact fallback, invalid vectors, updates/deletes, interrupted staging/publication, concurrent stale publishers, corruption and rollback. Python checks reconstruct the retained corpus from source pages and verify vector alignment, licences, hashes and immutable application launches. Real HTTP and browser tests exercise the running service. CI uses frozen data and vectors; it does not re-download the catalogue or run a large model.

[Final validation record](reports/final-validation.json) · [Architecture](docs/ARCHITECTURE.md) · [Ranking contract](docs/RANKING.md) · [Interview guide](docs/INTERVIEW.md) · [Limits](docs/LIMITS.md)

[Watch the actual automated browser walkthrough](docs/recordings/query-inspector-walkthrough.mp4). This is recorded local execution, not footage of manual work or an employer environment.

| Filtered execution trace | Index publication and rollback |
| --- | --- |
| ![Filtered retrieval trace](docs/screenshots/filtered-trace.png) | ![Recorded index lifecycle](docs/screenshots/index-history.png) |

| Corpus provenance | Mobile query comparison |
| --- | --- |
| ![Source and model provenance](docs/screenshots/corpus-provenance.png) | ![Responsive mobile view](docs/screenshots/mobile-comparison.png) |
