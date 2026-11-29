# Limits

- **Bounded source:** 6,000 UUID-ordered packages from a larger portal. This is not a representative sample, a full-catalogue replication or an underlying-dataset analysis. Two identical extraction passes are useful evidence but not a transactional snapshot guarantee.
- **Language grain:** English and French versions are separate documents. Unfiltered ranking can return both translations; package-level deduplication is not part of this contract.
- **Truncation:** 128 tokens include prefix, title and special tokens. 5,059 passages exceed the cap. No chunking or optimal-window claim is made.
- **Embedding objective:** E5 similarity is not a human relevance label. Twenty authored prompts are evaluation fixtures, not observed traffic. BM25 is a distinct lexical baseline; its different results are not automatically mistakes.
- **Scale:** 12,000 vectors in one merged Lucene segment on one local machine. No distributed Elasticsearch cluster, IVF implementation, production SLO, multi-tenant authorization or novel ANN algorithm is claimed.
- **Measurement:** warm fixed-order trials share host/JVM/OS caches. Fresh JVM runs do not flush storage caches. Timing excludes inference/HTTP/artifact verification and is not a capacity benchmark. Small repeated samples are reported descriptively, without unwarranted confidence intervals.
- **Visit budget:** a collector's early-termination budget can trigger a filtered exact fallback. It is not a cap on total query work. Counter types are kept separate.
- **Integrity:** SHA-256 identifies retained content and detects accidental corruption at defined boundaries; it is not a signature. Runtime generation files are trusted to remain immutable after publication. Hashes are verified on open/activation, and manifests on each acquisition; whole indexes are not continuously rehashed.
- **Publication:** same-volume atomic filesystem moves and advisory process locks, not distributed consensus. No general power-loss durability guarantee, automatic garbage collection or multi-host support.
- **UI scope:** a local fixture-query inspector with optional CLI encoding of new text. No hosted public deployment, authentication, rate limiting, or general inference API is provided. The server binds to loopback only.
- **Job reference:** Elastic's role is senior and used as a stretch engineering reference. This project does not establish the requested professional experience, employer affiliation or acceptance of an application.
- **Evidence:** screenshots and recording are actual automated local executions. Deliberate faults/edits and synthetic adversarial test vectors are labeled; no fabricated work history or manual-work claim is made.
