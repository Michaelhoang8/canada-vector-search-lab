# Architecture and decisions

```mermaid
flowchart LR
  A[Official CKAN pages] --> B[Twice-read frozen metadata]
  B --> C[Package-language documents]
  C --> D[Pinned local E5 ONNX]
  D --> E[Hashed float32 vector shards]
  C --> F[Java immutable generation builder]
  E --> F
  F --> G[Validated Lucene HNSW and BM25 index]
  G --> H[Atomic active pointer]
  H --> I[Leased request snapshot]
  I --> J[Instrumented Lucene retrieval]
  I --> K[Independent exhaustive Java oracle]
  J --> L[Paired query inspector]
  K --> L
  E --> M[Independent NumPy reconciliation]
```

## Boundaries

Python performs source capture, deterministic normalization, local model inference and an independent reference calculation. Java owns indexing, exact ranking, Lucene query instrumentation, generation lifecycle and the loopback HTTP API. The browser renders actual query results and retained benchmark evidence; it contains no approximate-search implementation or invented results.

The review application needs no Python model process. Its 20 query fixtures and corpus vectors are already encoded and hash-linked. New query text is supported by the local `query.py` → Java `search` CLI path. The browser is intentionally a controlled query inspector, not a free-text embedding service.

## Source and vector identity

Every document is one package ID plus `:en` or `:fr`. Original translations are retained; there is no machine translation or duplicate-row padding. The corpus manifest hashes the source manifest, the vector manifest hashes the corpus/model/query inputs, and each compressed document shard and binary vector shard has its own hash. Vector rows follow document shard order. The Java loader validates IDs, dimensions, finite values, normalization, counts and manifest links before building. It parses the exact bytes it verifies. Generation manifests preserve this lineage: browser/benchmark/fresh-process query bytes must match the active index, and the custom-query CLI checks the declared model revision, prefix and token cap. Retained benchmark/provenance responses reject a mismatched active vector snapshot.

Embedding weights are full-precision ONNX at a pinned model revision. Mean pooling uses the attention mask, then L2 normalization. Four intra-op threads and one inter-op thread bound inference parallelism. The deliberately low 128-token cap keeps this local experiment modest; truncation counts and token lengths are measured and exposed.

## Lucene index

Each source document has exact `id`, `language`, and `organization` fields, language-specific title/body text fields, and a 384-dimensional vector. English/French analyzers feed BM25; titles have query-time boost 2. The vector format is explicitly **unquantized `Lucene99HnswVectorsFormat(16, 100)`**, avoiding an implicit quantization change. Similarity is `DOT_PRODUCT` on normalized vectors. One merged segment keeps the small experiment inspectable; this is not evidence about multi-shard topology.

The query subclass observes real `KnnCollector` objects and the exact-filter iterator. It preserves Lucene's adaptive behavior: selective filters can bypass HNSW, and filtered early termination can trigger exact fallback. The separate exact oracle uses a bounded priority queue and double accumulation over original float32 values, with no call to Lucene's vector scorer. Candidate results are independently rescored before final deterministic ordering.

## Publication transaction

1. Build a uniquely named staging directory, containing source rows, vector bytes and a committed Lucene index.
2. Run Lucene `CheckIndex`, row/ID reconciliation and file-hash inventory checks.
3. Write a generation manifest and atomically rename staging to its immutable generation name.
4. Acquire a JVM path lock and an inter-process file lock. Check the caller's expected activation epoch.
5. Re-validate the target generation and atomically replace one `active.json` record containing the new epoch, manifest hash, previous generation and activation history.

The pointer is the only publication commit point. An interruption before it leaves the previous generation accepted. Staged/orphaned generations remain inspectable and are not automatically promoted. `ATOMIC_MOVE` is required; unsupported filesystems fail rather than silently using a weaker move. A file flush is requested for the pointer temporary file. This does **not** establish power-loss durability across arbitrary filesystems or distributed consensus.

Changes copy the immutable prior Lucene index, execute real `updateDocument`/`deleteDocuments` operations, and merge into a new generation. Full replacement rows are validated before changes; unknown deletes, duplicate IDs and conflicting delete/upsert instructions are rejected. Source rows/vectors are rewritten for the resulting generation to keep the oracle aligned. The demonstration update/delete is clearly labeled a fixture and is rolled back to the authentic source generation.

## Reader and integrity contract

Each request reads a complete pointer and retains one loaded generation. A pointer switch opens the replacement before releasing the manager's reference to the old reader. Existing leases can finish against the old generation. No generation directory is deleted automatically, so rollback remains possible.

All generation file hashes are checked on opening/activation, and the pointer-to-manifest hash is checked on every acquisition. A corrupt target fails closed; the service does not silently choose an older generation. **Artifact files are assumed immutable after publication.** The running process does not rehash every index byte on every query, and hashes are not signatures or a defence against an adversary controlling the repository/runtime directory.

The server launcher copies the built JAR into an ignored SHA-256-named runtime path before starting Java. This prevents a subsequent Maven package operation from changing the ZIP being lazily read by the running class loader; the associated failure has a regression test.

## HTTP boundary

The server binds to `127.0.0.1`, verifies loopback Host and same-origin browser POSTs, restricts paths/methods, caps request bytes, requires the exact JSON field set and validates types/ranges. Duplicate keys, concatenated JSON objects and trailing garbage are rejected. There are no HTTP mutation/admin routes, arbitrary file reads, cloud calls or credentials. It is a local review service without authentication or public-deployment hardening.
