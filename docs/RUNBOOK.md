# Runbook

## Review without model downloads

Install Java 21 and Python 3.13. From the repository root:

```sh
python scripts/run.py package
python scripts/run.py build
python scripts/run.py serve --port 8841
```

Open `http://127.0.0.1:8841`. `package` runs the Java tests and builds the executable JAR. The first dependency resolution needs internet; the application itself uses retained source/vector shards offline. If Maven is not installed, the helper downloads Maven 3.9.11 and checks a pinned SHA-512 distribution digest. Stop the foreground server with Ctrl+C.

The helper serves an immutable, content-addressed JAR under `runtime/apps/`. Use it instead of running a mutable `target/*.jar` while repackaging. New code requires restarting the server; the old process intentionally continues using its old application bytes.

## Correctness checks

```sh
python -m pip install -r requirements.txt
python scripts/corpus.py verify
python -m pytest -q
python scripts/run.py test
python scripts/reference.py reconcile
```

The Python suite checks all frozen pages, source-to-document derivation, vector shape/alignment/hash links, actual-run evidence and the immutable server launcher. Java tests include 1,200 real source documents and frozen E5 vectors, compared against a separate NumPy exact oracle. Deliberately synthetic vectors are reserved for adversarial unit cases and explicitly labeled.

For real service/browser checks, first build the index and run the lifecycle demonstration:

```sh
python scripts/run.py lifecycle
python -m pip install -r requirements-dev.txt
python -m playwright install chromium
python scripts/verify_service.py
```

On Windows the browser test uses installed Microsoft Edge by default. Set `BROWSER_CHANNEL=chromium` to use Playwright Chromium instead. On Linux the default is Chromium; CI installs its required system packages on Ubuntu 24.04. `verify_service.py` owns its child server and stops it on success or failure. Stop any separately running server on port 8841 first.

To save screenshots and a recording, install FFmpeg on PATH and run:

```sh
python scripts/verify_service.py --capture
```

They go to `runtime/screenshots` and `runtime/recordings`. Browser checks use reduced motion and wait for completed rendering.

## Reproduce the benchmark

```sh
python scripts/run.py benchmark --repeats 5
python scripts/reference.py reconcile
python scripts/fresh_process.py
```

This writes 300 cases and raw warm timings, verifies them independently, then launches five fresh JVMs. Host load and JVM warm-up change milliseconds. The retained query fixtures and ranking/filter denominators must still reconcile; no speed threshold is used as a correctness gate. Fresh processes do not flush OS caches.

## Rehydrate or rerun E5

```sh
python -m pip install -r requirements.txt
python scripts/embed.py download
python scripts/embed.py build
python scripts/validate_model.py
python scripts/run.py build
```

The pinned full-precision model/tokenizer download is about 487 MB. Files must match `config/model-lock.json` before loading; there is no silent model-version fallback. ONNX CPU uses four intra-op threads and one inter-op thread. The retained run encoded 12,000 passages in about four minutes on this host; other machines can be slower. Shards and manifest hashes are rewritten from actual output. A changed encoder/model requires an explicit new lock and a new index generation, not a relabeling of old vectors.

New custom text:

```sh
python scripts/query.py "qualité de l'eau au Canada" --output runtime/query.json
python scripts/run.py search --vector-file runtime/query.json
```

The Java CLI requires the same declared model/revision, query prefix, token cap, dimensions, finite values and normalization as the index. A declaration is a compatibility contract, not a cryptographic proof of how an arbitrary externally supplied vector was generated.

## Refresh source deliberately

```sh
python scripts/corpus.py fetch
python scripts/embed.py build
python scripts/reference.py ci
python scripts/run.py build
```

`fetch` reads the first 6,000 licensed packages in ascending UUID order twice and fails if selected content/order or source count differs. It writes content-addressed raw/derived shards. This is a new bounded slice, not a full-catalogue synchronization, deletion feed or transactional snapshot. The frozen golden counts/tests document the delivered snapshot; a deliberate refresh requires reviewing and updating those expectations and generated reports.

Source preparation does not alter the accepted runtime pointer. Changed source/model/query manifests invalidate the prior input chain; the builder will reject mismatched vectors. The service rejects a UI provenance response that would combine refreshed files with an older index. Complete preparation and a new validated index activation before presenting new data.

## Publication, rollback and recovery

`build` stages and validates a new index before an atomic pointer swap. The lifecycle command executes a clearly labeled title-change/deletion fixture, verifies an interrupted publication, activates the fixture, checks an old reader, rejects a stale epoch and rolls back to the original generation. It leaves the authentic source active.

```sh
python scripts/run.py inspect
python scripts/run.py lifecycle
```

`inspect` reports the active pointer and unreferenced generations. An interrupted staging directory or fully built orphan is **not** automatically activated. Keep it for diagnosis or remove it manually only after checking the active/previous IDs and stopping readers. There is deliberately no automatic garbage collector or destructive recovery command.

If the active manifest or artifact is corrupt, startup/activation fails closed. Restore verified artifacts or rebuild from retained inputs; do not edit the active pointer to guess at a fallback. Rollback validates the prior target and uses an optimistic epoch; a corrupt target or stale epoch cannot replace the current pointer.

The local filesystem must support atomic moves within the runtime volume. Pointer-file flushing is used, but this experiment does not establish resilience to arbitrary power loss, network-filesystem semantics or multi-host coordination. Runtime files are assumed immutable after publication; see the integrity boundary in the architecture document.

## The warmer, colder page

```sh
python -m pip install scikit-learn
python -m warmer.prepare
python scripts/run.py walk
node warmer/build.mjs
```

The first command that runs here takes about 40 seconds and only needs doing if the pages change. It writes `warmer/points.bin` and `warmer/pages.json`. `walk` builds the neighbours in Java and scores them, and the last line packs the page.
