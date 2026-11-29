package ca.searchlab;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GenerationContractTest {
  @TempDir Path temp;

  @Test
  void benchmarkAndFreshProcessQueriesRejectModifiedFixtureBytes() throws Exception {
    Path file = temp.resolve("data/query-vectors.json");
    Json.write(
        file, java.util.Map.of("queries", java.util.List.of(java.util.Map.of("id", "original"))));
    Corpus corpus =
        new Corpus(
            SearchContractTest.fixture(10).entries,
            java.util.Map.of("query_vectors_sha256", Json.sha(file)));
    assertEquals("original", Main.loadQueries(temp, corpus).get(0).path("id").asText());
    Json.write(
        file, java.util.Map.of("queries", java.util.List.of(java.util.Map.of("id", "modified"))));
    assertThrows(IOException.class, () -> Main.loadQueries(temp, corpus));
  }

  @Test
  void retainedJsonUsesLfAcrossHostPlatforms() throws Exception {
    byte[] bytes =
        Json.bytes(java.util.Map.of("outer", java.util.Map.of("value", "French été\nsecond line")));
    String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    assertFalse(text.contains("\r\n"));
    assertTrue(text.endsWith("\n"));
    assertEquals(
        "French été\nsecond line",
        Json.MAPPER.readTree(bytes).path("outer").path("value").asText());
  }

  @Test
  void queryModelAndFrozenQueryHashRemainBoundToGeneration() throws Exception {
    var lineage =
        java.util.Map.of(
            "query_vectors_sha256",
            "a".repeat(64),
            "model",
            "model-id",
            "revision",
            "pinned-revision");
    Corpus source = new Corpus(SearchContractTest.fixture(10).entries, lineage);
    try (var store = SearchContractTest.ready(temp, source);
        var lease = store.acquire()) {
      assertEquals(lineage, lease.loaded.corpus.lineage);
      assertThrows(IOException.class, () -> lease.loaded.corpus.requireQueryHash("b".repeat(64)));
      lease.loaded.corpus.requireQueryHash("a".repeat(64));
      var query =
          Json.MAPPER
              .createObjectNode()
              .put("model", "model-id")
              .put("revision", "pinned-revision")
              .put("prefix", "query: ")
              .put("max_tokens", 128);
      lease.loaded.corpus.requireModel(query);
      query.put("revision", "different-revision");
      assertThrows(IllegalArgumentException.class, () -> lease.loaded.corpus.requireModel(query));
      assertEquals(lineage, source.apply(List.of(), List.of("doc-0001")).lineage);
    }
  }

  @Test
  void updateDeleteAndOldReaderAreSnapshotConsistent() throws Exception {
    try (var store = SearchContractTest.ready(temp, SearchContractTest.fixture(30));
        var old = store.acquire()) {
      String original = old.loaded.id;
      var entry = old.loaded.corpus.entries.getFirst();
      var metadata = entry.metadata().deepCopy().put("title", "Changed title");
      String changed =
          store.stageChanges(
              original,
              List.of(new Corpus.Entry(metadata, SearchContractTest.unit(40))),
              List.of("doc-0001"),
              Generations.Fault.NONE);
      store.activate(changed, 1, "controlled-test", Generations.Fault.NONE);
      try (var fresh = store.acquire()) {
        assertEquals(30, old.loaded.reader.numDocs());
        assertEquals(29, fresh.loaded.reader.numDocs());
        assertTrue(old.loaded.corpus.byId.containsKey("doc-0001"));
        assertFalse(fresh.loaded.corpus.byId.containsKey("doc-0001"));
        assertEquals("Changed title", fresh.loaded.corpus.byId.get(entry.id()).title());
        var updatedVectorHit =
            fresh.loaded.engine.searcher.search(
                    new org.apache.lucene.search.KnnFloatVectorQuery(
                        "vector",
                        SearchContractTest.unit(40),
                        1,
                        new org.apache.lucene.search.TermQuery(
                            new org.apache.lucene.index.Term("id", entry.id()))),
                    1)
                .scoreDocs[0];
        assertEquals(1f, updatedVectorHit.score, 1e-6f);
        assertEquals(
            entry.id(),
            fresh.loaded.reader.storedFields().document(updatedVectorHit.doc).get("id"));
        assertNotEquals("Changed title", old.loaded.corpus.byId.get(entry.id()).title());
        assertEquals(
            1,
            old.loaded
                .engine
                .exact(
                    SearchContractTest.request(
                        SearchContractTest.unit(0), new SearchEngine.Filter("any", ""), 1, 1, 100))
                .hits()
                .getFirst()
                .score());
      }
      store.rollback(2);
      try (var rollback = store.acquire()) {
        assertEquals(original, rollback.loaded.id);
        assertEquals(30, rollback.loaded.reader.numDocs());
      }
    }
  }

  @Test
  void failedStagingCannotChangeAcceptedPointer() throws Exception {
    try (var store = SearchContractTest.ready(temp, SearchContractTest.fixture(10))) {
      byte[] pointer = Files.readAllBytes(temp.resolve("active.json"));
      assertThrows(
          IOException.class,
          () ->
              store.stage(
                  SearchContractTest.fixture(20),
                  null,
                  "fault fixture",
                  Generations.Fault.AFTER_INDEX));
      assertArrayEquals(pointer, Files.readAllBytes(temp.resolve("active.json")));
      assertTrue(store.unreferenced().stream().anyMatch(s -> s.startsWith(".stage-")));
      try (var lease = store.acquire()) {
        assertEquals(10, lease.loaded.reader.numDocs());
      }
    }
    try (var recovered = new Generations(temp);
        var lease = recovered.acquire()) {
      assertEquals(10, lease.loaded.reader.numDocs());
    }
  }

  @Test
  void interruptedPointerSwapLeavesValidatedOrphanWithoutActivation() throws Exception {
    try (var store = SearchContractTest.ready(temp, SearchContractTest.fixture(10))) {
      var before = store.pointer();
      String next =
          store.stage(
              SearchContractTest.fixture(20), null, "fault fixture", Generations.Fault.NONE);
      assertThrows(
          IOException.class,
          () -> store.activate(next, 1, "fault fixture", Generations.Fault.BEFORE_POINTER));
      assertEquals(before, store.pointer());
      assertTrue(store.unreferenced().contains(next));
    }
    try (var recovered = new Generations(temp);
        var lease = recovered.acquire()) {
      assertEquals(10, lease.loaded.reader.numDocs());
    }
  }

  @Test
  void staleConcurrentWritersCannotBothPublish() throws Exception {
    try (var first = SearchContractTest.ready(temp, SearchContractTest.fixture(10));
        var second = new Generations(temp)) {
      String a =
          first.stage(SearchContractTest.fixture(11), null, "a fixture", Generations.Fault.NONE);
      String b =
          second.stage(SearchContractTest.fixture(12), null, "b fixture", Generations.Fault.NONE);
      var gate = new CountDownLatch(1);
      try (var workers = Executors.newFixedThreadPool(2)) {
        var left =
            workers.submit(
                () -> {
                  gate.await();
                  try {
                    first.activate(a, 1, "a", Generations.Fault.NONE);
                    return true;
                  } catch (IllegalStateException stale) {
                    return false;
                  }
                });
        var right =
            workers.submit(
                () -> {
                  gate.await();
                  try {
                    second.activate(b, 1, "b", Generations.Fault.NONE);
                    return true;
                  } catch (IllegalStateException stale) {
                    return false;
                  }
                });
        gate.countDown();
        assertNotEquals(left.get(), right.get());
        assertEquals(2, first.pointer().path("epoch").asLong());
      }
    }
  }

  @Test
  void corruptionFailsClosedAndDoesNotChooseAnOlderGeneration() throws Exception {
    String original;
    try (var store = SearchContractTest.ready(temp, SearchContractTest.fixture(10))) {
      original = store.pointer().path("active").asText();
      String next =
          store.stage(
              SearchContractTest.fixture(11), original, "fault fixture", Generations.Fault.NONE);
      store.activate(next, 1, "publish-test", Generations.Fault.NONE);
      Path vectors = store.generationPath(next).resolve("vectors.f32");
      byte[] raw = Files.readAllBytes(vectors);
      raw[0] ^= 1;
      Files.write(vectors, raw);
      assertThrows(IOException.class, store::acquire);
      assertEquals(next, store.pointer().path("active").asText());
      assertNotEquals(original, store.pointer().path("active").asText());
    }
    try (var restarted = new Generations(temp)) {
      assertThrows(IOException.class, restarted::acquire);
    }
  }

  @Test
  void corruptRollbackTargetCannotReplaceCurrentGeneration() throws Exception {
    try (var store = SearchContractTest.ready(temp, SearchContractTest.fixture(10))) {
      String old = store.pointer().path("active").asText();
      String next =
          store.stage(SearchContractTest.fixture(11), old, "fault fixture", Generations.Fault.NONE);
      store.activate(next, 1, "publish", Generations.Fault.NONE);
      Files.writeString(store.generationPath(old).resolve("documents.jsonl"), "corrupt");
      assertThrows(IOException.class, () -> store.rollback(2));
      assertEquals(next, store.pointer().path("active").asText());
      assertEquals(2, store.pointer().path("epoch").asLong());
    }
  }

  @Test
  void manifestMutationIsDetectedEvenWithCachedReader() throws Exception {
    try (var store = SearchContractTest.ready(temp, SearchContractTest.fixture(10));
        var first = store.acquire()) {
      Files.writeString(store.generationPath(first.loaded.id).resolve("manifest.json"), "{}");
      assertThrows(IOException.class, store::acquire);
      assertEquals(10, first.loaded.reader.numDocs());
    }
  }

  @Test
  void traversalAndExtraArtifactAreRejected() throws Exception {
    try (var store = SearchContractTest.ready(temp, SearchContractTest.fixture(10))) {
      assertThrows(IllegalArgumentException.class, () -> store.generationPath("../escape"));
      assertThrows(IllegalArgumentException.class, () -> Json.contained(temp, "../escape"));
      String id = store.pointer().path("active").asText();
      Files.writeString(store.generationPath(id).resolve("surprise.txt"), "unexpected");
      assertThrows(IOException.class, store::acquire);
    }
  }

  @Test
  void rollbackRequiresHistoryAndStaleEpochIsRejected() throws Exception {
    try (var store = SearchContractTest.ready(temp, SearchContractTest.fixture(10))) {
      assertThrows(IllegalStateException.class, () -> store.rollback(1));
      String id = store.pointer().path("active").asText();
      assertThrows(
          IllegalStateException.class,
          () -> store.activate(id, 0, "stale", Generations.Fault.NONE));
    }
  }
}
