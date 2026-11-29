# Data and model provenance

## Official source

Publisher: Government of Canada Open Government Portal. [API guide](https://open.canada.ca/en/access-our-application-programming-interface-api) · [API endpoint](https://open.canada.ca/data/en/api/3/action/package_search).

The exact GET URLs are retained per page in `data/source-manifest.json`. Selection is `fq=license_id:ca-ogl-lgo`, `sort=id asc`, 500 records per page, starts 0 through 5,500. At extraction there were 36,314 matching packages; the first 6,000 were selected. The first/last UUID, ordered ID-list hash, UTC start/end, exact response-byte hashes and compressed-byte hashes are retained. Each selected page's complete record array was fetched again and matched canonically, with an unchanged matching source count.

This is an observed stable **two-pass bounded extraction**, not a server-side transactional snapshot. It is not the full portal, a statistically representative sample, or a sample of Canadian citizens. Catalogue metadata is indexed; linked CSV/GIS/other dataset resources are not fetched. No synthetic volume or translated copies were added.

The accepted fields are original package UUID, translated title/notes, organization name/title, metadata modification timestamp and licence ID. HTML tags/entities are normalized and whitespace is collapsed. Both language versions require a title and description; missing-language rows would be recorded as skipped rather than invented. The retained source has 6,000 English plus 6,000 French documents, with no skips. The publisher's modification timestamps are preserved as strings; no unsupported timezone or temporal trend is inferred from them.

Licence: **Open Government Licence – Canada**. [Terms](https://open.canada.ca/en/open-government-licence-canada). Required attribution: **Contains information licensed under the Open Government Licence – Canada.** Every accepted package's original licence ID is checked. Source and model provenance are separate from the repository's software MIT licence.

## Model and actual inference

- Model: [`intfloat/multilingual-e5-small`](https://huggingface.co/intfloat/multilingual-e5-small), model-card licence MIT.
- Revision: `614241f622f53c4eeff9890bdc4f31cfecc418b3`.
- Files: official `onnx/model.onnx`, tokenizer JSON and configuration files at that exact revision. Exact URLs, byte counts and SHA-256 values are committed in `config/model-lock.json`.
- Backend: ONNX Runtime CPUExecutionProvider, full-precision ONNX, four intra-op threads, one inter-op thread, sequential execution. No paid inference service or GPU was used.
- Passage input: `passage: {title}\n{description}`. Query input: `query: {text}`. The same English prefix strings are required for French inputs.
- Token cap: 128 total tokens including prefix/special tokens. Masked mean pooling of the 384-dimensional token output, followed by L2 normalization; output is little-endian float32.

The actual run made 751 inference calls and encoded 12,000 passages plus 20 queries in approximately 251 seconds on the shared host. Original passage-token lengths: median 115, p95 400, maximum 3,902. **5,059 passages exceeded the cap.** The UI source inspector shows full descriptions while clearly explaining the encoder cap.

`reports/model-validation.json` records executed checks for query/passage prefix differences, padding-mask invariance, identical truncated suffixes, vector shape/norm, invalid-prefix rejection and reproduction of a retained source embedding. This is evidence of the actual backend, not merely an installed dependency. CI checks the retained artifacts offline and does not pretend to rerun this large model.

## Frozen artifacts and rehydration

Raw response pages are gzip-compressed with deterministic timestamp zero. Derived JSONL documents and float32 vectors are sharded, hash-checked and committed; no committed data shard exceeds 50 MB. Model weights and generated Lucene indexes live under ignored `.cache/` and `runtime/` paths. Model files are downloaded only from the pinned revision and must match the lock before loading. The index can be rebuilt from committed documents/vectors without network data access or model inference.

`corpus.py fetch` is an explicit online refresh operation. It can capture a different bounded source slice and invalidates the previous vector manifest chain until embeddings are rebuilt. It does not modify an accepted runtime index. A new runtime generation is activated only after the full input chain and index validate; failed publication leaves the previous active index intact. Do not call a refreshed source comparable to a previous full catalogue or infer publisher deletions from this bounded slice.

## Fixtures

`config/queries.json` contains authored benchmark prompts, not actual user traffic. Unit tests use deliberately constructed vectors/rows for ties, invalid values and failure cases. The lifecycle demo edits one title and removes one language document, labels the operation a controlled fixture and restores the original generation. None of these changes is presented as a government revision or a human relevance judgment.
