package ca.searchlab;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SearchContractTest {
  @TempDir Path temp;

  static float[] unit(int coordinate) {
    float[] vector = new float[384];
    vector[coordinate] = 1;
    return vector;
  }

  static Corpus.Entry entry(String id, String language, String organization, float[] vector) {
    var metadata =
        Json.MAPPER
            .createObjectNode()
            .put("id", id)
            .put("language", language)
            .put("organization", organization)
            .put("title", "Water quality " + id)
            .put("description", "River water monitoring in Canada");
    return new Corpus.Entry(metadata, vector);
  }

  static Corpus fixture(int count) {
    var entries = new ArrayList<Corpus.Entry>();
    for (int i = 0; i < count; i++) {
      float[] vector = unit(i % 384);
      entries.add(
          entry(
              String.format("doc-%04d", i),
              i % 2 == 0 ? "en" : "fr",
              i < 2 ? "rare" : "common",
              vector));
    }
    return new Corpus(entries);
  }

  static SearchEngine.Request request(
      float[] vector, SearchEngine.Filter filter, int k, int candidates, int visit) {
    return new SearchEngine.Request("water quality", vector, filter, k, candidates, visit);
  }

  static Generations ready(Path temp, Corpus corpus) throws Exception {
    var generations = new Generations(temp);
    String id =
        generations.stage(
            corpus, null, "Deliberate unit-test vectors; not source data", Generations.Fault.NONE);
    generations.activate(id, 0, "test", Generations.Fault.NONE);
    return generations;
  }

  @Test
  void exactUsesDoubleDotAndStableIdTieBreak() throws Exception {
    Corpus data =
        new Corpus(
            List.of(
                entry("z", "en", "org", unit(0)),
                entry("a", "en", "org", unit(0)),
                entry("b", "fr", "org", unit(1))));
    try (var generations = ready(temp, data);
        var lease = generations.acquire()) {
      var exact =
          lease.loaded.engine.exact(
              request(unit(0), new SearchEngine.Filter("any", ""), 1, 1, 100));
      assertEquals("a", exact.hits().getFirst().id());
      assertEquals(1, exact.hits().getFirst().score());
      assertEquals(3, exact.scores().size());
    }
  }

  @Test
  void tieAwareCreditDoesNotHideMissingStrictlyBetterHit() {
    var exact =
        new SearchEngine.Exact(
            List.of(new SearchEngine.Hit("best", .9), new SearchEngine.Hit("a", .5)),
            Map.of("best", .9, "a", .5, "b", .5, "c", .5),
            0);
    var missingBest =
        SearchEngine.agreement(
            exact, List.of(new SearchEngine.Hit("b", .5), new SearchEngine.Hit("c", .5)));
    assertEquals(.5, missingBest.get("tie_aware_recall"));
    var alternateTie =
        SearchEngine.agreement(
            exact, List.of(new SearchEngine.Hit("best", .9), new SearchEngine.Hit("b", .5)));
    assertEquals(1., alternateTie.get("tie_aware_recall"));
    assertEquals(.5, alternateTie.get("strict_id_recall"));
  }

  @Test
  void filteredRetrievalCannotLeakAndUsesEligibleDenominator() throws Exception {
    try (var generations = ready(temp, fixture(30));
        var lease = generations.acquire()) {
      var result =
          lease.loaded.engine.compare(
              request(unit(0), new SearchEngine.Filter("en", "rare"), 10, 10, 100));
      assertEquals(1, result.get("eligible_documents"));
      assertEquals(1, result.get("recall_denominator"));
      var tree = Json.MAPPER.valueToTree(result);
      assertEquals("doc-0000", tree.path("approximate").get(0).path("id").asText());
      assertEquals("Exact filtered scan", tree.path("trace").path("route").asText());
      assertEquals(0, tree.path("trace").path("hnsw_visited_vectors").asInt());
      assertEquals(1, tree.path("trace").path("exact_filter_iterator_visits").asInt());
    }
  }

  @Test
  void emptyFilterRecallIsUndefined() throws Exception {
    try (var generations = ready(temp, fixture(30));
        var lease = generations.acquire()) {
      var result =
          Json.MAPPER.valueToTree(
              lease.loaded.engine.compare(
                  request(unit(0), new SearchEngine.Filter("en", "absent"), 10, 10, 100)));
      assertEquals(0, result.path("recall_denominator").asInt());
      assertTrue(result.path("agreement").path("tie_aware_recall").isNull());
      assertEquals(0, result.path("approximate").size());
    }
  }

  @Test
  void actualCollectorReportsWorkAndBudgetTermination() throws Exception {
    try (var generations = ready(temp, fixture(800));
        var lease = generations.acquire()) {
      var request = request(unit(0), new SearchEngine.Filter("any", ""), 10, 150, 64);
      var result = Json.MAPPER.valueToTree(lease.loaded.engine.compare(request));
      assertTrue(result.path("trace").path("hnsw_visited_vectors").asLong() >= 64);
      assertTrue(result.path("trace").path("early_terminated_collectors").asInt() > 0);
      assertEquals("HNSW", result.path("trace").path("route").asText());
    }
  }

  @Test
  void selectiveBudgetFallbackIsVisibleRatherThanClaimedAsHnswSuccess() throws Exception {
    try (var generations = ready(temp, fixture(800));
        var lease = generations.acquire()) {
      var result =
          Json.MAPPER.valueToTree(
              lease.loaded.engine.compare(
                  request(unit(0), new SearchEngine.Filter("en", ""), 10, 150, 64)));
      assertEquals("HNSW then exact fallback", result.path("trace").path("route").asText());
      assertTrue(result.path("trace").path("exact_filter_iterator_visits").asLong() >= 400);
      assertEquals(1, result.path("agreement").path("tie_aware_recall").asDouble());
    }
  }

  @Test
  void invalidVectorsAreRejected() {
    assertThrows(IllegalArgumentException.class, () -> Corpus.validateVector(new float[383]));
    assertThrows(IllegalArgumentException.class, () -> Corpus.validateVector(new float[384]));
    for (float value : new float[] {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
      float[] vector = unit(0);
      vector[12] = value;
      assertThrows(IllegalArgumentException.class, () -> Corpus.validateVector(vector));
    }
    float[] tooLong = unit(0);
    tooLong[0] = 2;
    assertThrows(IllegalArgumentException.class, () -> Corpus.validateVector(tooLong));
  }

  @Test
  void invalidQueryContractsAreRejected() {
    var filter = new SearchEngine.Filter("any", "");
    assertThrows(IllegalArgumentException.class, () -> request(unit(0), filter, 0, 10, 100));
    assertThrows(IllegalArgumentException.class, () -> request(unit(0), filter, 10, 9, 100));
    assertThrows(IllegalArgumentException.class, () -> request(unit(0), filter, 10, 513, 100));
    assertThrows(IllegalArgumentException.class, () -> request(unit(0), filter, 10, 10, 63));
    assertThrows(IllegalArgumentException.class, () -> new SearchEngine.Filter("de", ""));
    assertThrows(IllegalArgumentException.class, () -> new SearchEngine.Filter("en", "../escape"));
    assertThrows(
        IllegalArgumentException.class, () -> Main.vector(Json.MAPPER.createArrayNode().add("1")));
  }

  @Test
  void duplicateIdsAndConflictingChangesAreRejected() {
    var entry = entry("same", "en", "org", unit(0));
    assertThrows(IllegalArgumentException.class, () -> new Corpus(List.of(entry, entry)));
    var corpus = new Corpus(List.of(entry));
    assertThrows(IllegalArgumentException.class, () -> corpus.apply(List.of(), List.of("missing")));
    assertThrows(
        IllegalArgumentException.class, () -> corpus.apply(List.of(entry), List.of("same")));
    assertThrows(
        IllegalArgumentException.class, () -> corpus.apply(List.of(entry, entry), List.of()));
  }

  @Test
  void representativeFrozenE5SubsetMatchesIndependentNumpyReference() throws Exception {
    Corpus frozen = Corpus.loadFrozen(Path.of(".").toAbsolutePath().normalize());
    var selected = new ArrayList<Corpus.Entry>();
    // Every tenth package, both languages. Selection is fixed before ANN metrics.
    for (int i = 0; i < frozen.entries.size(); i++)
      if ((i / 2) % 10 == 0) selected.add(frozen.entries.get(i));
    var reference = Json.read(Path.of("data/ci-exact-reference.json"));
    assertEquals(reference.path("documents").asInt(), selected.size());
    try (var generations = ready(temp, new Corpus(selected));
        var lease = generations.acquire()) {
      var queries = Json.read(Path.of("data/query-vectors.json")).path("queries");
      for (int i = 0; i < 4; i++) {
        var query = queries.get(i);
        var request =
            new SearchEngine.Request(
                query.path("text").asText(),
                Main.vector(query.path("vector")),
                new SearchEngine.Filter("any", ""),
                10,
                150,
                Integer.MAX_VALUE);
        var result = Json.MAPPER.valueToTree(lease.loaded.engine.compare(request));
        var expected = reference.path("queries").get(i).path("top10");
        for (int j = 0; j < 10; j++) {
          assertEquals(
              expected.get(j).path("id").asText(), result.path("exact").get(j).path("id").asText());
          assertEquals(
              expected.get(j).path("score").asDouble(),
              result.path("exact").get(j).path("score").asDouble(),
              1e-12);
        }
        assertTrue(result.path("agreement").path("tie_aware_recall").asDouble() >= .9);
      }
    }
  }
}
