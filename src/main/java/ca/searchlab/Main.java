package ca.searchlab;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Main {
  public static void main(String[] args) throws Exception {
    if (args.length == 0)
      throw new IllegalArgumentException(
          "Commands: build, benchmark, serve, lifecycle, inspect, search, walk");
    Path root = Path.of(".").toAbsolutePath().normalize();
    if (args[0].equals("walk")) {
      SmallWorld.write(root);
      return;
    }
    try (var generations = new Generations(root.resolve("runtime"))) {
      switch (args[0]) {
        case "build" -> {
          Corpus corpus = Corpus.loadFrozen(root);
          long epoch = generations.pointer().path("epoch").asLong();
          String id =
              generations.stage(
                  corpus,
                  null,
                  "Frozen Government of Canada catalogue metadata; original source rows",
                  Generations.Fault.NONE);
          JsonNode pointer =
              generations.activate(id, epoch, "publish-source-snapshot", Generations.Fault.NONE);
          var report = new LinkedHashMap<String, Object>();
          report.put("built_utc", Instant.now().toString());
          report.put("pointer", pointer);
          report.put(
              "manifest", Json.read(generations.generationPath(id).resolve("manifest.json")));
          report.put("corpus_manifest_sha256", Json.sha(root.resolve("data/corpus-manifest.json")));
          report.put("vector_manifest_sha256", Json.sha(root.resolve("data/vector-manifest.json")));
          Json.write(root.resolve("reports/index-build.json"), report);
          System.out.println(
              "Built and activated " + id + " with " + corpus.entries.size() + " documents");
        }
        case "benchmark" ->
            benchmark(root, generations, args.length > 1 ? Integer.parseInt(args[1]) : 5);
        case "serve" ->
            new Server(root, generations, args.length > 1 ? Integer.parseInt(args[1]) : 8841).run();
        case "lifecycle" -> lifecycle(root, generations);
        case "probe" -> {
          long started = System.nanoTime();
          try (var lease = generations.acquire()) {
            double openMs = SearchEngine.millis(started);
            JsonNode query = loadQueries(root, lease.loaded.corpus).get(0);
            var result =
                lease.loaded.engine.compare(
                    new SearchEngine.Request(
                        query.path("text").asText(),
                        vector(query.path("vector")),
                        new SearchEngine.Filter("any", ""),
                        10,
                        50,
                        Integer.MAX_VALUE));
            System.out.println(
                Json.MAPPER.writeValueAsString(
                    Map.of(
                        "generation",
                        lease.loaded.id,
                        "artifact_verification_and_open_ms",
                        openMs,
                        "first_search_timing_ms",
                        result.get("timing_ms"),
                        "agreement",
                        result.get("agreement"),
                        "trace",
                        result.get("trace"),
                        "vector_api_enabled",
                        ModuleLayer.boot().findModule("jdk.incubator.vector").isPresent())));
          }
        }
        case "inspect" ->
            System.out.println(
                Json.MAPPER.writeValueAsString(
                    Map.of(
                        "pointer",
                        generations.pointer(),
                        "unreferenced",
                        generations.unreferenced())));
        case "search" -> {
          if (args.length < 2)
            throw new IllegalArgumentException("search requires a query-vector JSON file");
          JsonNode input = Json.read(Path.of(args[1]));
          try (var lease = generations.acquire()) {
            lease.loaded.corpus.requireModel(input);
            var request =
                new SearchEngine.Request(
                    input.path("text").asText(),
                    vector(input.path("vector")),
                    new SearchEngine.Filter("any", ""),
                    10,
                    50,
                    Integer.MAX_VALUE);
            System.out.println(
                Json.MAPPER.writeValueAsString(lease.loaded.engine.compare(request)));
          }
        }
        default -> throw new IllegalArgumentException("Unknown command");
      }
    }
  }

  static JsonNode loadQueries(Path root, Corpus corpus) throws java.io.IOException {
    byte[] bytes = Files.readAllBytes(root.resolve("data/query-vectors.json"));
    corpus.requireQueryHash(Json.sha(bytes));
    return Json.MAPPER.readTree(bytes).path("queries");
  }

  static float[] vector(JsonNode array) {
    if (!array.isArray() || array.size() != Corpus.DIMENSIONS)
      throw new IllegalArgumentException("Expected vector array of length 384");
    float[] vector = new float[Corpus.DIMENSIONS];
    for (int i = 0; i < vector.length; i++) {
      if (!array.get(i).isNumber())
        throw new IllegalArgumentException("Vector entries must be numeric");
      vector[i] = array.get(i).floatValue();
    }
    Corpus.validateVector(vector);
    return vector;
  }

  @SuppressWarnings("unchecked")
  static void benchmark(Path root, Generations generations, int repeats) throws Exception {
    if (repeats < 1 || repeats > 20)
      throw new IllegalArgumentException("Expected 1–20 repeated trials");
    var cases = new ArrayList<Map<String, Object>>();
    long began = System.nanoTime();
    try (var lease = generations.acquire()) {
      SearchEngine engine = lease.loaded.engine;
      JsonNode queries = loadQueries(root, engine.corpus);
      for (JsonNode query : queries) {
        String language = query.path("language").asText();
        var scenarios = new LinkedHashMap<String, SearchEngine.Filter>();
        scenarios.put("all", new SearchEngine.Filter("any", ""));
        scenarios.put("language", new SearchEngine.Filter(language, ""));
        scenarios.put("department", new SearchEngine.Filter(language, "nrcan-rncan"));
        scenarios.put("two-documents", new SearchEngine.Filter("any", "casdo-ocena"));
        scenarios.put("empty", new SearchEngine.Filter("any", "fixture-no-such-organization"));
        for (var scenario : scenarios.entrySet()) {
          for (int candidates : new int[] {10, 50, 150}) {
            var request =
                new SearchEngine.Request(
                    query.path("text").asText(),
                    vector(query.path("vector")),
                    scenario.getValue(),
                    10,
                    candidates,
                    Integer.MAX_VALUE);
            // Warm-up for this specific query/filter/pool; the JVM and OS caches remain shared.
            engine.compare(request);
            engine.compare(request);
            Map<String, Object> result = null;
            var samples = new ArrayList<Object>();
            for (int repeat = 0; repeat < repeats; repeat++) {
              Map<String, Object> current = engine.compare(request);
              if (result == null) result = current;
              else if (!result.get("agreement").equals(current.get("agreement")))
                throw new IllegalStateException("Unstable fixed-generation agreement");
              samples.add(current.get("timing_ms"));
            }
            result.put("query_id", query.path("id").asText());
            result.put("scenario", scenario.getKey());
            result.put("samples_ms", samples);
            // Keep ranked IDs/scores for independent reconciliation; UI fetches full source
            // descriptions separately.
            for (String name : List.of("exact", "approximate", "lexical")) {
              var hits = (List<Map<String, Object>>) result.get(name);
              result.put(
                  name,
                  hits.stream()
                      .map(hit -> Map.of("id", hit.get("id"), "score", hit.get("score")))
                      .toList());
            }
            cases.add(result);
          }
        }
        System.out.println("Benchmarked " + query.path("id").asText());
      }
      var report = new LinkedHashMap<String, Object>();
      report.put("recorded_utc", Instant.now().toString());
      report.put("generation", lease.loaded.id);
      report.put("source_documents", engine.corpus.entries.size());
      report.put(
          "fixture_scope",
          "20 project-authored bilingual queries × 5 filters × 3 candidate pools; no human"
              + " relevance judgments");
      report.put("repeats", repeats);
      report.put("warmups_per_case", 2);
      report.put(
          "timing_scope",
          "In-process exact scoring, Lucene retrieval plus rerank, BM25; excludes model inference,"
              + " HTTP, artifact verification. Fixed serial order; shared host and OS caches.");
      report.put("java", System.getProperty("java.version"));
      report.put("os", System.getProperty("os.name"));
      report.put("available_processors", Runtime.getRuntime().availableProcessors());
      report.put("max_heap_bytes", Runtime.getRuntime().maxMemory());
      report.put(
          "vector_api_enabled", ModuleLayer.boot().findModule("jdk.incubator.vector").isPresent());
      report.put("elapsed_seconds", (System.nanoTime() - began) / 1e9);
      report.put("vector_manifest_sha256", Json.sha(root.resolve("data/vector-manifest.json")));
      report.put("cases", cases);
      Json.write(root.resolve("reports/benchmark.json"), report);
      System.out.println("Wrote " + cases.size() + " benchmark cases");
    }
  }

  static void lifecycle(Path root, Generations generations) throws Exception {
    JsonNode before = generations.pointer();
    String sourceId = before.path("active").asText();
    var checks = new LinkedHashMap<String, Object>();
    try (var held = generations.acquire()) {
      Corpus.Entry original = held.loaded.corpus.entries.getFirst();
      Corpus.Entry deleted = held.loaded.corpus.entries.get(1);
      var metadata = original.metadata().deepCopy();
      metadata.put(
          "title", "[CONTROLLED FIXTURE] Revised title for atomic-generation verification");
      Corpus.Entry changed = new Corpus.Entry(metadata, original.vector());
      String updated =
          generations.stageChanges(
              sourceId, List.of(changed), List.of(deleted.id()), Generations.Fault.NONE);
      try {
        generations.activate(
            updated,
            before.path("epoch").asLong(),
            "injected-interruption",
            Generations.Fault.BEFORE_POINTER);
        throw new AssertionError("Expected injected failure");
      } catch (java.io.IOException expected) {
        checks.put("interruption_preserves_pointer", generations.pointer().equals(before));
      }
      JsonNode activated =
          generations.activate(
              updated, before.path("epoch").asLong(), "controlled-fixture", Generations.Fault.NONE);
      try (var fresh = generations.acquire()) {
        checks.put("new_reader_sees_deletion", !fresh.loaded.corpus.byId.containsKey(deleted.id()));
        checks.put(
            "new_reader_sees_update",
            fresh.loaded.corpus.byId.get(original.id()).title().startsWith("[CONTROLLED FIXTURE]"));
        checks.put(
            "old_reader_keeps_original",
            held.loaded.corpus.byId.containsKey(deleted.id())
                && held.loaded.corpus.byId.get(original.id()).title().equals(original.title()));
        checks.put(
            "old_reader_still_searches",
            held.loaded
                    .engine
                    .exact(
                        new SearchEngine.Request(
                            original.title(),
                            original.vector(),
                            new SearchEngine.Filter("any", ""),
                            10,
                            50,
                            Integer.MAX_VALUE))
                    .hits()
                    .size()
                == 10);
      }
      try {
        generations.activate(
            updated, before.path("epoch").asLong(), "stale", Generations.Fault.NONE);
        throw new AssertionError("Stale activation accepted");
      } catch (IllegalStateException expected) {
        checks.put("stale_epoch_rejected", true);
      }
      generations.rollback(activated.path("epoch").asLong());
      checks.put(
          "rollback_restores_source",
          generations.pointer().path("active").asText().equals(sourceId));
    }
    if (checks.values().stream().anyMatch(value -> !Boolean.TRUE.equals(value)))
      throw new AssertionError("Lifecycle check failed");
    Json.write(
        root.resolve("reports/lifecycle.json"),
        Map.of(
            "recorded_utc",
            Instant.now().toString(),
            "fixture_notice",
            "Deliberate title update, deletion and interrupted publication; not a real government"
                + " revision",
            "source_generation",
            sourceId,
            "final_pointer",
            generations.pointer(),
            "checks",
            checks));
    System.out.println("Lifecycle checks passed; authentic source generation restored");
  }
}
