# Interview guide

## A conversational introduction

“I built a search-engine comparison over real bilingual Government of Canada catalogue metadata. The interesting part was proving what the approximate search was doing. I wrote a separate exact ranking implementation, instrumented Lucene’s HNSW collectors, and compared both under the same filters. I also built an index-publication workflow so a failed update cannot replace the accepted index and an existing reader can finish against its original version.”

Use this explanation only after reproducing the commands and inspecting the code. Describe AI/tool assistance honestly when asked. The screenshots and recording show actual automated execution; they are not evidence of unaided manual work or employment.

## What data did you use?

“The Canadian Open Government Portal has an official CKAN API. I froze 6,000 licensed catalogue packages in UUID order and retained the exact responses. Each package already supplied English and French descriptions, so I had 12,000 search documents. I did not download the underlying datasets, fabricate records or generate translations. I fetched the chosen records twice to detect changes during extraction.”

Be precise: this is a bounded slice, not the full catalogue or a representative statistical sample. The live filtered source count was 36,314 at extraction. A document is a package-language pair, so unfiltered results can contain both translations of one package.

## What makes this more than calling a vector database?

“I extended Lucene’s query path to observe the actual collectors and exact-filter fallback. I implemented the exhaustive top-k oracle separately, including deterministic tie rules, then checked it with a third implementation in NumPy. I also used real Lucene update/delete operations inside immutable index generations and tested publication races, interrupted staging and rollback.”

The HNSW algorithm itself is Lucene’s implementation; do not claim to have invented a new algorithm or contributed this code to Elasticsearch. IVF and distributed sharding are not implemented.

## What did the experiment show?

“The candidate pool mattered. Across the 20 unfiltered fixture queries, mean exact top-10 agreement was 82% at a pool of 10, 98% at 50 and 100% at 150. One French transport query was particularly poor at the smallest pool, with zero exact-ID matches. I kept that failure in the report. Larger pools cost more retrieval work, and selective filters could switch Lucene into an exact scan.”

That is agreement with an embedding-space ranking, **not** proof that users prefer the results. There are no human relevance judgments or business-uplift claims. Timings exclude model inference and HTTP; the shared-host results are not a production SLA or capacity estimate.

## Why have both strict and tie-aware agreement?

“The exact reference breaks ties by document ID so reruns are predictable. But two documents can have essentially the same vector score. Strict ID agreement penalizes choosing the other tied document. The boundary-aware metric gives limited credit for those ties while still requiring every strictly better result. I included a test proving that multiple boundary ties cannot hide a missing best result.”

The denominator is `min(k, eligible documents)`. Empty filters return undefined recall, not a misleading perfect score.

## What does the visited count mean?

“It is read from Lucene’s real `KnnCollector.visitedCount`, not inferred from the number of returned hits. I report exact-filter iterator work separately. The requested candidate pool is not a graph-node budget, and a filtered search can exceed the collector budget overall by falling back to an exact scan.”

Open **Filters & settings**, choose French and `nrcan-rncan`, pool 150 and visit limit 64. The trace should show HNSW followed by exact fallback, including the actual exact-filter visits.

## How did the model run?

“I used the official full-precision ONNX export of a pinned multilingual E5-small revision. It ran locally on CPU with four threads. I checked query versus passage prefixes, padding masks, normalization and truncation. To bound local compute I used 128 tokens, and I measured that 5,059 passages were truncated.”

The cap is a real limitation. The corpus includes long descriptions; a future relevance study should compare longer inputs or passage chunking. The project does not claim that the current cap is optimal.

## What happens if publication fails?

“A complete generation is built and hash-checked first. Only one active-pointer file is atomically replaced, under a process lock and expected epoch. A failure before that point leaves the old pointer intact. Readers retain a generation lease, so a new activation cannot mix old metadata with new vectors halfway through a query. Rollback validates the previous generation before switching back.”

This is a local filesystem protocol, not distributed consensus or proof of power-loss durability. Artifact hashes are checked on opening/activation; the process assumes published files remain immutable and does not rehash the whole index on every request.

## A useful debugging story

“During browser testing I rebuilt the executable JAR while the server was running. Java loads some classes lazily, so changing the underlying ZIP caused class-loading errors. I changed the launcher to run a content-addressed immutable JAR copy and added regression tests. That is the same immutability principle used for the search indexes.”

## What would you do next?

Collect independent relevance judgments before making quality claims; compare title/description chunking and a longer token cap; test more graph configurations and a substantially larger corpus; randomize benchmark order and use a controlled host; then consider multi-segment/shard behavior and index retention policies. Those are future work, not current features.

## Resume phrasing grounded in the evidence

- Built a Java/Lucene vector-search laboratory over 12,000 real bilingual Canadian catalogue documents, with local multilingual E5 embeddings and independent exact-ranking reconciliation.
- Implemented instrumented filtered retrieval, deterministic ranking/tie contracts, immutable index publication, copy-on-write updates/deletes, rollback and concurrent-reader tests.
- Evaluated 300 retrieval cases with repeated measurements and a query inspector exposing ranking differences, actual collector work and source/model lineage.
