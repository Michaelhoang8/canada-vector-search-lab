package ca.searchlab;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.en.EnglishAnalyzer;
import org.apache.lucene.analysis.fr.FrenchAnalyzer;
import org.apache.lucene.analysis.miscellaneous.PerFieldAnalyzerWrapper;
import org.apache.lucene.codecs.KnnVectorsFormat;
import org.apache.lucene.codecs.lucene103.Lucene103Codec;
import org.apache.lucene.codecs.lucene99.Lucene99HnswVectorsFormat;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.CheckIndex;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.store.FSDirectory;

/** Immutable generations and a single atomically replaced activation record. */
final class Generations implements AutoCloseable {
  private static final java.util.concurrent.ConcurrentHashMap<
          Path, java.util.concurrent.locks.ReentrantLock>
      JVM_LOCKS = new java.util.concurrent.ConcurrentHashMap<>();

  enum Fault {
    NONE,
    AFTER_INDEX,
    BEFORE_POINTER
  }

  final Path root;
  private Loaded cached;

  Generations(Path root) throws IOException {
    this.root = root.toAbsolutePath().normalize();
    Files.createDirectories(this.root.resolve("generations"));
  }

  static Document document(Corpus.Entry entry) {
    var doc = new Document();
    doc.add(new StringField("id", entry.id(), Field.Store.YES));
    doc.add(new StringField("language", entry.language(), Field.Store.NO));
    doc.add(new StringField("organization", entry.organization(), Field.Store.NO));
    doc.add(new TextField("title_" + entry.language(), entry.title(), Field.Store.NO));
    doc.add(new TextField("body_" + entry.language(), entry.description(), Field.Store.NO));
    doc.add(
        new KnnFloatVectorField("vector", entry.vector(), VectorSimilarityFunction.DOT_PRODUCT));
    return doc;
  }

  private static void writeIndex(
      Path path, Corpus corpus, Path previous, List<Corpus.Entry> upserts, List<String> deletions)
      throws IOException {
    Files.createDirectories(path);
    if (previous != null) {
      try (var files = Files.list(previous)) {
        for (Path file : files.filter(Files::isRegularFile).toList()) {
          if (!file.getFileName().toString().equals("write.lock"))
            Files.copy(file, path.resolve(file.getFileName()));
        }
      }
    }
    try (Analyzer english = new EnglishAnalyzer();
        Analyzer french = new FrenchAnalyzer();
        Analyzer analyzer =
            new PerFieldAnalyzerWrapper(english, Map.of("title_fr", french, "body_fr", french));
        FSDirectory directory = FSDirectory.open(path)) {
      var config = new IndexWriterConfig(analyzer);
      config.setOpenMode(
          previous == null ? IndexWriterConfig.OpenMode.CREATE : IndexWriterConfig.OpenMode.APPEND);
      config.setUseCompoundFile(false);
      config.setRAMBufferSizeMB(128);
      config.setCodec(
          new Lucene103Codec() {
            @Override
            public KnnVectorsFormat getKnnVectorsFormatForField(String field) {
              return new Lucene99HnswVectorsFormat(16, 100);
            }
          });
      try (var writer = new IndexWriter(directory, config)) {
        if (previous == null) {
          for (Corpus.Entry entry : corpus.entries) writer.addDocument(document(entry));
        } else {
          for (String id : deletions) writer.deleteDocuments(new Term("id", id));
          for (Corpus.Entry entry : upserts)
            writer.updateDocument(new Term("id", entry.id()), document(entry));
        }
        writer.forceMerge(1);
        writer.commit();
      }
      try (var check = new CheckIndex(directory)) {
        if (!check.checkIndex().clean) throw new IOException("Lucene CheckIndex failed");
      }
      try (var reader = DirectoryReader.open(directory)) {
        if (reader.numDocs() != corpus.entries.size())
          throw new IOException("Index count differs from source");
      }
    }
  }

  String stage(Corpus corpus, String parent, String description, Fault fault) throws IOException {
    return stageInternal(corpus, parent, description, fault, null, List.of(), List.of());
  }

  String stageChanges(
      String parent, List<Corpus.Entry> upserts, List<String> deletions, Fault fault)
      throws IOException {
    try (Loaded source = open(parent, null)) {
      Corpus changed = source.corpus.apply(upserts, deletions);
      return stageInternal(
          changed,
          parent,
          "Controlled update/delete fixture; not a publisher revision",
          fault,
          generationPath(parent).resolve("index"),
          upserts,
          deletions);
    }
  }

  private String stageInternal(
      Corpus corpus,
      String parent,
      String description,
      Fault fault,
      Path previous,
      List<Corpus.Entry> upserts,
      List<String> deletions)
      throws IOException {
    String id = "g-" + UUID.randomUUID();
    Path staging = root.resolve("generations/.stage-" + id);
    Files.createDirectory(staging);
    var rows = new ByteArrayOutputStream();
    var compact = new com.fasterxml.jackson.databind.ObjectMapper();
    ByteBuffer vectors =
        ByteBuffer.allocate(corpus.entries.size() * Corpus.DIMENSIONS * Float.BYTES)
            .order(ByteOrder.LITTLE_ENDIAN);
    for (Corpus.Entry entry : corpus.entries) {
      rows.write(compact.writeValueAsBytes(entry.metadata()));
      rows.write('\n');
      for (float value : entry.vector()) vectors.putFloat(value);
    }
    Files.write(staging.resolve("documents.jsonl"), rows.toByteArray());
    Files.write(staging.resolve("vectors.f32"), vectors.array());
    writeIndex(staging.resolve("index"), corpus, previous, upserts, deletions);
    if (fault == Fault.AFTER_INDEX)
      throw new IOException("Injected interruption after index commit");
    var files = new LinkedHashMap<String, Object>();
    try (var paths = Files.walk(staging)) {
      for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
        files.put(
            staging.relativize(path).toString().replace('\\', '/'),
            Map.of("sha256", Json.sha(path), "bytes", Files.size(path)));
      }
    }
    var manifest = new LinkedHashMap<String, Object>();
    manifest.put("id", id);
    manifest.put("parent", parent);
    manifest.put("created_utc", Instant.now().toString());
    manifest.put("description", description);
    manifest.put("documents", corpus.entries.size());
    manifest.put("lineage", corpus.lineage);
    manifest.put(
        "index_operation",
        previous == null ? "full build" : "copy-on-write Lucene updateDocument/deleteDocuments");
    manifest.put("upserts", upserts.stream().map(Corpus.Entry::id).toList());
    manifest.put("deletions", deletions);
    manifest.put("dimensions", Corpus.DIMENSIONS);
    manifest.put("lucene", "10.3.1");
    manifest.put("vector_format", "Lucene99HnswVectorsFormat; unquantized float32; DOT_PRODUCT");
    manifest.put("graph", Map.of("max_connections", 16, "beam_width", 100, "merged_segments", 1));
    manifest.put("files", files);
    Json.write(staging.resolve("manifest.json"), manifest);
    Files.move(staging, generationPath(id), StandardCopyOption.ATOMIC_MOVE);
    try (Loaded checked = open(id, Json.sha(generationPath(id).resolve("manifest.json")))) {
      if (checked.corpus.entries.size() != corpus.entries.size())
        throw new IOException("Staged count failed");
    }
    return id;
  }

  Path generationPath(String id) {
    if (id == null || !id.matches("g-[a-f0-9-]{36}"))
      throw new IllegalArgumentException("Invalid generation ID");
    return root.resolve("generations").resolve(id);
  }

  JsonNode pointer() throws IOException {
    Path path = root.resolve("active.json");
    return Files.exists(path) ? Json.read(path) : Json.MAPPER.createObjectNode().put("epoch", 0);
  }

  /** Advisory inter-process lock + synchronized JVM operation + optimistic epoch. */
  synchronized JsonNode activate(String id, long expectedEpoch, String action, Fault fault)
      throws IOException {
    var jvmLock =
        JVM_LOCKS.computeIfAbsent(root, ignored -> new java.util.concurrent.locks.ReentrantLock());
    jvmLock.lock();
    try {
      try (FileChannel channel =
              FileChannel.open(
                  root.resolve("activation.lock"),
                  StandardOpenOption.CREATE,
                  StandardOpenOption.WRITE);
          var ignored = channel.lock()) {
        JsonNode before = pointer();
        if (before.path("epoch").asLong() != expectedEpoch)
          throw new IllegalStateException("Stale activation epoch");
        String manifestHash = Json.sha(generationPath(id).resolve("manifest.json"));
        try (Loaded checked = open(id, manifestHash)) {
          /* Full verification before activation. */
        }
        if (fault == Fault.BEFORE_POINTER)
          throw new IOException("Injected interruption before pointer swap");
        var after = Json.MAPPER.createObjectNode();
        after.put("epoch", expectedEpoch + 1);
        after.put("active", id);
        after.put("manifest_sha256", manifestHash);
        if (before.has("active")) after.put("previous", before.path("active").asText());
        after.put("activated_utc", Instant.now().toString());
        after.put("action", action);
        var history = after.putArray("history");
        if (before.has("history")) before.path("history").forEach(history::add);
        history.add(
            Json.MAPPER
                .createObjectNode()
                .put("epoch", expectedEpoch + 1)
                .put("generation", id)
                .put("action", action));
        Json.atomicWrite(root.resolve("active.json"), after);
        return after;
      }
    } finally {
      jvmLock.unlock();
    }
  }

  synchronized JsonNode rollback(long expectedEpoch) throws IOException {
    JsonNode before = pointer();
    if (!before.has("previous")) throw new IllegalStateException("No previous generation");
    return activate(before.path("previous").asText(), expectedEpoch, "rollback", Fault.NONE);
  }

  static final class Loaded implements AutoCloseable {
    final String id;
    final Corpus corpus;
    final FSDirectory directory;
    final DirectoryReader reader;
    final SearchEngine engine;
    int references = 1;

    Loaded(String id, Corpus corpus, FSDirectory directory, DirectoryReader reader) {
      this.id = id;
      this.corpus = corpus;
      this.directory = directory;
      this.reader = reader;
      this.engine = new SearchEngine(corpus, new IndexSearcher(reader));
    }

    synchronized void retain() {
      if (references == 0) throw new IllegalStateException("Closed generation");
      references++;
    }

    @Override
    public synchronized void close() throws IOException {
      if (--references == 0) {
        reader.close();
        directory.close();
      }
      if (references < 0) throw new IllegalStateException("Generation released twice");
    }
  }

  Loaded open(String id, String expectedManifest) throws IOException {
    Path generation = generationPath(id);
    Path manifestPath = generation.resolve("manifest.json");
    byte[] manifestBytes = Files.readAllBytes(manifestPath);
    if (expectedManifest != null && !Json.sha(manifestBytes).equals(expectedManifest))
      throw new IOException("Manifest integrity failure");
    JsonNode manifest = Json.MAPPER.readTree(manifestBytes);
    if (!manifest.path("id").asText().equals(id)
        || manifest.path("dimensions").asInt() != Corpus.DIMENSIONS) {
      throw new IOException("Generation manifest contract failed");
    }
    var expectedPaths = new java.util.HashSet<String>();
    var fields = manifest.path("files").fields();
    while (fields.hasNext()) {
      var field = fields.next();
      Path path = Json.contained(generation, field.getKey());
      expectedPaths.add(field.getKey());
      Corpus.requireHash(path, field.getValue().path("sha256").asText());
      if (Files.size(path) != field.getValue().path("bytes").asLong())
        throw new IOException("Generation byte count mismatch");
    }
    try (var paths = Files.walk(generation)) {
      var actual =
          paths
              .filter(Files::isRegularFile)
              .map(generation::relativize)
              .map(Path::toString)
              .map(s -> s.replace('\\', '/'))
              .filter(s -> !s.equals("manifest.json"))
              .collect(java.util.stream.Collectors.toSet());
      if (!actual.equals(expectedPaths))
        throw new IOException("Generation file inventory mismatch");
    }
    var rows = Corpus.readRows(Files.readAllBytes(generation.resolve("documents.jsonl")));
    byte[] vectorBytes = Files.readAllBytes(generation.resolve("vectors.f32"));
    if (vectorBytes.length != rows.size() * Corpus.DIMENSIONS * 4)
      throw new IOException("Generation vector alignment failed");
    var buffer = ByteBuffer.wrap(vectorBytes).order(ByteOrder.LITTLE_ENDIAN);
    var entries = new ArrayList<Corpus.Entry>();
    for (var row : rows) {
      float[] vector = new float[Corpus.DIMENSIONS];
      for (int i = 0; i < vector.length; i++) vector[i] = buffer.getFloat();
      entries.add(new Corpus.Entry(row, vector));
    }
    var lineage = new java.util.HashMap<String, String>();
    manifest
        .path("lineage")
        .fields()
        .forEachRemaining(field -> lineage.put(field.getKey(), field.getValue().asText()));
    Corpus corpus = new Corpus(entries, lineage);
    if (corpus.entries.size() != manifest.path("documents").asInt())
      throw new IOException("Generation row count mismatch");
    FSDirectory directory = FSDirectory.open(generation.resolve("index"));
    try {
      DirectoryReader reader = DirectoryReader.open(directory);
      if (reader.numDocs() != corpus.entries.size()) {
        reader.close();
        throw new IOException("Lucene/source count mismatch");
      }
      var stored = reader.storedFields();
      var ids = new java.util.HashSet<String>();
      for (int i = 0; i < reader.maxDoc(); i++) ids.add(stored.document(i).get("id"));
      if (!ids.equals(corpus.byId.keySet())) {
        reader.close();
        throw new IOException("Lucene/source ID mismatch");
      }
      return new Loaded(id, corpus, directory, reader);
    } catch (Throwable failure) {
      directory.close();
      throw failure;
    }
  }

  final class Lease implements AutoCloseable {
    final Loaded loaded;
    final long epoch;
    private boolean closed;

    Lease(Loaded loaded, long epoch) {
      this.loaded = loaded;
      this.epoch = epoch;
    }

    @Override
    public synchronized void close() throws IOException {
      if (!closed) {
        closed = true;
        loaded.close();
      }
    }
  }

  synchronized Lease acquire() throws IOException {
    JsonNode pointer = pointer();
    if (!pointer.has("active")) throw new IllegalStateException("No active generation");
    String id = pointer.path("active").asText();
    // Verify pointer->manifest on every acquisition, all artifact bytes when opening.
    Corpus.requireHash(
        generationPath(id).resolve("manifest.json"), pointer.path("manifest_sha256").asText());
    if (cached == null || !cached.id.equals(id)) {
      Loaded replacement = open(id, pointer.path("manifest_sha256").asText());
      Loaded old = cached;
      cached = replacement;
      if (old != null) old.close();
    }
    cached.retain();
    return new Lease(cached, pointer.path("epoch").asLong());
  }

  List<String> unreferenced() throws IOException {
    JsonNode active = pointer();
    try (var files = Files.list(root.resolve("generations"))) {
      return files
          .map(p -> p.getFileName().toString())
          .filter(
              name ->
                  !name.equals(active.path("active").asText())
                      && !name.equals(active.path("previous").asText()))
          .sorted()
          .toList();
    }
  }

  @Override
  public synchronized void close() throws IOException {
    if (cached != null) {
      cached.close();
      cached = null;
    }
  }
}
