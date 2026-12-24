package ca.searchlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** In-memory source rows, separate from Lucene's own vector storage and scoring. */
final class Corpus {
  static final int DIMENSIONS = 384;

  record Entry(ObjectNode metadata, float[] vector) {
    Entry {
      metadata = metadata.deepCopy();
      vector = vector.clone();
      validateVector(vector);
    }

    String id() {
      return metadata.path("id").asText();
    }

    String language() {
      return metadata.path("language").asText();
    }

    String organization() {
      return metadata.path("organization").asText();
    }

    String title() {
      return metadata.path("title").asText();
    }

    String description() {
      return metadata.path("description").asText();
    }
  }

  final List<Entry> entries;
  final Map<String, Entry> byId;
  final Map<String, String> lineage;

  Corpus(List<Entry> input) {
    this(input, Map.of());
  }

  Corpus(List<Entry> input, Map<String, String> lineage) {
    this.lineage = Map.copyOf(lineage);
    if (input.isEmpty()) throw new IllegalArgumentException("Corpus cannot be empty");
    entries = input.stream().sorted(java.util.Comparator.comparing(Entry::id)).toList();
    var index = new HashMap<String, Entry>();
    for (Entry entry : entries) {
      if (entry.id().isBlank()
          || !List.of("en", "fr").contains(entry.language())
          || entry.organization().isBlank()
          || entry.title().isBlank()
          || entry.description().isBlank()) {
        throw new IllegalArgumentException("Invalid document metadata");
      }
      if (index.put(entry.id(), entry) != null)
        throw new IllegalArgumentException("Duplicate document ID");
    }
    byId = Map.copyOf(index);
  }

  static void validateVector(float[] vector) {
    if (vector == null || vector.length != DIMENSIONS)
      throw new IllegalArgumentException("Expected 384 dimensions");
    double norm = 0;
    for (float value : vector) {
      if (!Float.isFinite(value)) throw new IllegalArgumentException("Vector must be finite");
      norm += (double) value * value;
    }
    if (Math.abs(norm - 1) > 1e-4)
      throw new IllegalArgumentException("Vector must be L2 normalized");
  }

  static Corpus loadFrozen(Path root) throws IOException {
    byte[] vectorManifestBytes = Files.readAllBytes(root.resolve("data/vector-manifest.json"));
    JsonNode vectors = Json.MAPPER.readTree(vectorManifestBytes);
    JsonNode metadata =
        Json.MAPPER.readTree(
            verifiedBytes(
                root.resolve("data/corpus-manifest.json"),
                vectors.path("corpus_manifest_sha256").asText()));
    requireHash(
        root.resolve("data/source-manifest.json"),
        metadata.path("source_manifest_sha256").asText());
    requireHash(root.resolve("config/model-lock.json"), vectors.path("model_lock_sha256").asText());
    requireHash(
        root.resolve("data/query-vectors.json"), vectors.path("query_vectors_sha256").asText());
    requireHash(root.resolve("config/queries.json"), vectors.path("query_source_sha256").asText());
    if (vectors.path("dimensions").asInt() != DIMENSIONS)
      throw new IOException("Vector dimension contract failed");
    var rows = new ArrayList<ObjectNode>();
    for (JsonNode shard : metadata.path("shards")) {
      Path file = Json.contained(root, shard.path("path").asText());
      byte[] compressed = verifiedBytes(file, shard.path("sha256").asText());
      byte[] raw;
      try (var gzip = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
        raw = gzip.readAllBytes();
      }
      if (!Json.sha(raw).equals(shard.path("raw_sha256").asText()))
        throw new IOException("Text hash mismatch");
      var current = readRows(raw);
      if (current.size() != shard.path("rows").asInt())
        throw new IOException("Text shard count mismatch");
      rows.addAll(current);
    }
    var entries = new ArrayList<Entry>();
    int position = 0;
    for (JsonNode shard : vectors.path("shards")) {
      if (shard.path("start").asInt() != position)
        throw new IOException("Vector shard alignment mismatch");
      Path file = Json.contained(root, shard.path("path").asText());
      byte[] raw = verifiedBytes(file, shard.path("sha256").asText());
      int count = shard.path("rows").asInt();
      if (raw.length != count * DIMENSIONS * Float.BYTES)
        throw new IOException("Vector shard byte count mismatch");
      ByteBuffer buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
      for (int i = 0; i < count; i++) {
        float[] vector = new float[DIMENSIONS];
        for (int j = 0; j < DIMENSIONS; j++) vector[j] = buffer.getFloat();
        if (position >= rows.size()) throw new IOException("Too many vectors");
        entries.add(new Entry(rows.get(position++), vector));
      }
    }
    if (position != rows.size()
        || position != vectors.path("documents").asInt()
        || position != metadata.path("documents").asInt())
      throw new IOException("Document/vector conservation failed");
    return new Corpus(
        entries,
        Map.of(
            "source_manifest_sha256", metadata.path("source_manifest_sha256").asText(),
            "corpus_manifest_sha256", vectors.path("corpus_manifest_sha256").asText(),
            "vector_manifest_sha256", Json.sha(vectorManifestBytes),
            "model_lock_sha256", vectors.path("model_lock_sha256").asText(),
            "query_vectors_sha256", vectors.path("query_vectors_sha256").asText(),
            "model", vectors.path("model").asText(),
            "revision", vectors.path("revision").asText()));
  }

  static List<ObjectNode> readRows(byte[] raw) throws IOException {
    var result = new ArrayList<ObjectNode>();
    try (var reader =
        new BufferedReader(
            new InputStreamReader(new ByteArrayInputStream(raw), StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        JsonNode node = Json.MAPPER.readTree(line);
        if (!(node instanceof ObjectNode object))
          throw new IOException("Expected JSON document object");
        result.add(object);
      }
    }
    return result;
  }

  static void requireHash(Path file, String expected) throws IOException {
    verifiedBytes(file, expected);
  }

  static byte[] verifiedBytes(Path file, String expected) throws IOException {
    byte[] bytes = Files.readAllBytes(file);
    if (!expected.matches("[a-f0-9]{64}") || !Json.sha(bytes).equals(expected))
      throw new IOException("Integrity failure: " + file.getFileName());
    return bytes;
  }

  /** Changes are complete replacement rows, never patches with ambiguous null semantics. */
  Corpus apply(List<Entry> upserts, List<String> deletions) {
    var changed = new HashSet<String>();
    var result = new HashMap<>(byId);
    for (String id : deletions) {
      if (!changed.add(id) || result.remove(id) == null)
        throw new IllegalArgumentException("Duplicate or unknown deletion");
    }
    for (Entry entry : upserts) {
      if (!changed.add(entry.id()))
        throw new IllegalArgumentException("Conflicting changes for ID");
      result.put(entry.id(), entry);
    }
    return new Corpus(new ArrayList<>(result.values()), lineage);
  }

  void requireQueryHash(String hash) throws IOException {
    if (!hash.equals(lineage.get("query_vectors_sha256")))
      throw new IOException("Query vectors do not match active index lineage");
  }

  void requireModel(JsonNode query) {
    if (!query.path("model").asText().equals(lineage.get("model"))
        || !query.path("revision").asText().equals(lineage.get("revision"))
        || !query.path("prefix").asText().equals("query: ")
        || query.path("max_tokens").asInt() != 128) {
      throw new IllegalArgumentException(
          "Query model/revision/prefix/token-cap does not match index contract");
    }
  }
}
