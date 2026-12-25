package ca.searchlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

/** Loopback-only inspection server; no administrative or arbitrary-file routes. */
final class Server {
  private final Path root;
  private final Generations generations;
  private final int port;
  private final JsonNode queries;
  private final String queryHash;

  Server(Path root, Generations generations, int port) throws IOException {
    if (port < 1024 || port > 65535) throw new IllegalArgumentException("Invalid port");
    this.root = root;
    this.generations = generations;
    this.port = port;
    byte[] queryBytes = Files.readAllBytes(root.resolve("data/query-vectors.json"));
    queryHash = Json.sha(queryBytes);
    queries = Json.MAPPER.readTree(queryBytes).path("queries");
  }

  void run() throws Exception {
    try (var initial = generations.acquire()) {
      initial.loaded.corpus.requireQueryHash(queryHash);
      System.out.println("Validated generation " + initial.loaded.id);
    }
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
    var executor = Executors.newFixedThreadPool(4);
    server.setExecutor(executor);
    server.createContext("/", this::handle);
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  server.stop(0);
                  executor.shutdownNow();
                }));
    server.start();
    System.out.println("Query inspector: http://127.0.0.1:" + port);
    new CountDownLatch(1).await();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try {
      String host = exchange.getRequestHeaders().getFirst("Host");
      if (host == null || !(host.equals("127.0.0.1:" + port) || host.equals("localhost:" + port))) {
        respond(exchange, 403, Map.of("error", "Loopback Host required"));
        return;
      }
      String path = exchange.getRequestURI().getPath();
      if (path.equals("/api/search") && exchange.getRequestMethod().equals("POST")) {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && !origin.equals("http://" + host)) {
          respond(exchange, 403, Map.of("error", "Same-origin request required"));
          return;
        }
        if (!"application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type"))) {
          respond(exchange, 415, Map.of("error", "Content-Type application/json required"));
          return;
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(4097);
        if (bytes.length > 4096) {
          respond(exchange, 413, Map.of("error", "Request too large"));
          return;
        }
        JsonNode body = Json.MAPPER.readTree(bytes);
        if (body == null || !body.isObject())
          throw new IllegalArgumentException("Expected JSON object");
        var names = new HashSet<String>();
        body.fieldNames().forEachRemaining(names::add);
        if (!names.equals(
            Set.of("query_id", "language", "organization", "k", "candidates", "visit_limit")))
          throw new IllegalArgumentException("Unexpected or missing request fields");
        for (String name : Set.of("query_id", "language", "organization"))
          if (!body.path(name).isTextual())
            throw new IllegalArgumentException("Expected string " + name);
        for (String name : Set.of("k", "candidates", "visit_limit"))
          if (!body.path(name).isIntegralNumber() || !body.path(name).canConvertToInt())
            throw new IllegalArgumentException("Expected integer " + name);
        JsonNode query = null;
        for (JsonNode candidate : queries)
          if (candidate.path("id").asText().equals(body.path("query_id").asText()))
            query = candidate;
        if (query == null) throw new IllegalArgumentException("Unknown fixture query ID");
        var request =
            new SearchEngine.Request(
                query.path("text").asText(),
                Main.vector(query.path("vector")),
                new SearchEngine.Filter(
                    body.path("language").asText(), body.path("organization").asText()),
                body.path("k").asInt(),
                body.path("candidates").asInt(),
                body.path("visit_limit").asInt());
        try (var lease = generations.acquire()) {
          lease.loaded.corpus.requireQueryHash(queryHash);
          var result = lease.loaded.engine.compare(request);
          result.put("generation", lease.loaded.id);
          result.put("epoch", lease.epoch);
          result.put("query_id", body.path("query_id").asText());
          respond(exchange, 200, result);
        }
        return;
      }
      if (!exchange.getRequestMethod().equals("GET")) {
        respond(exchange, 405, Map.of("error", "Method not allowed"));
        return;
      }
      switch (path) {
        case "/api/meta" -> {
          try (var lease = generations.acquire()) {
            var lineage = lease.loaded.corpus.lineage;
            Corpus.requireHash(
                root.resolve("data/corpus-manifest.json"),
                lineage.getOrDefault("corpus_manifest_sha256", ""));
            Corpus.requireHash(
                root.resolve("data/source-manifest.json"),
                lineage.getOrDefault("source_manifest_sha256", ""));
            Corpus.requireHash(
                root.resolve("data/vector-manifest.json"),
                lineage.getOrDefault("vector_manifest_sha256", ""));
          }
          var cleanQueries = new ArrayList<Object>();
          for (JsonNode query : queries)
            cleanQueries.add(
                Map.of(
                    "id",
                    query.path("id").asText(),
                    "text",
                    query.path("text").asText(),
                    "language",
                    query.path("language").asText()));
          respond(
              exchange,
              200,
              Map.of(
                  "queries",
                  cleanQueries,
                  "corpus",
                  Json.read(root.resolve("data/corpus-manifest.json")),
                  "source",
                  Json.read(root.resolve("data/source-manifest.json")),
                  "vectors",
                  Json.read(root.resolve("data/vector-manifest.json")),
                  "pointer",
                  generations.pointer()));
        }
        case "/api/benchmark" -> {
          JsonNode report = Json.read(root.resolve("reports/benchmark.json"));
          try (var lease = generations.acquire()) {
            if (!report
                .path("vector_manifest_sha256")
                .asText()
                .equals(lease.loaded.corpus.lineage.get("vector_manifest_sha256")))
              throw new IOException("Recorded benchmark does not match active vector lineage");
          }
          respond(exchange, 200, report);
        }
        case "/api/lifecycle" -> {
          JsonNode report = Json.read(root.resolve("reports/lifecycle.json"));
          try (var lease = generations.acquire()) {
            if (!report.path("source_generation").asText().equals(lease.loaded.id))
              throw new IOException(
                  "Recorded lifecycle does not match active source generation; rerun lifecycle");
          }
          respond(exchange, 200, report);
        }
        case "/warmer" -> {
          // One file with its own script, style, fonts and data, and nothing from anywhere else.
          send(
              exchange,
              200,
              Files.readAllBytes(root.resolve("warmer/index.html")),
              "text/html; charset=utf-8",
              "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline';"
                  + " font-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
        }
        case "/Crisis.woff2", "/Onest.woff2" ->
            send(
                exchange,
                200,
                Files.readAllBytes(root.resolve("warmer/page").resolve(path.substring(1))),
                "font/woff2");
        case "/", "/app.js", "/style.css" -> {
          String file = path.equals("/") ? "index.html" : path.substring(1);
          String type =
              file.endsWith("html")
                  ? "text/html"
                  : file.endsWith("js") ? "text/javascript" : "text/css";
          send(
              exchange,
              200,
              Files.readAllBytes(root.resolve("web").resolve(file)),
              type + "; charset=utf-8");
        }
        default -> respond(exchange, 404, Map.of("error", "Not found"));
      }
    } catch (IllegalArgumentException
        | com.fasterxml.jackson.core.JsonProcessingException failure) {
      respond(
          exchange,
          400,
          Map.of("error", failure.getMessage() == null ? "Invalid request" : failure.getMessage()));
    } catch (Exception failure) {
      System.err.println(
          "Request failed: " + failure.getClass().getSimpleName() + ": " + failure.getMessage());
      respond(
          exchange, 503, Map.of("error", "Generation or report unavailable; inspect server log"));
    } finally {
      exchange.close();
    }
  }

  private static void respond(HttpExchange exchange, int code, Object body) throws IOException {
    send(exchange, code, Json.bytes(body), "application/json; charset=utf-8");
  }

  private static void send(HttpExchange exchange, int code, byte[] bytes, String type)
      throws IOException {
    send(
        exchange,
        code,
        bytes,
        type,
        "default-src 'self'; style-src 'self'; script-src 'self'; img-src 'self' data:;"
            + " object-src 'none'; base-uri 'none'; frame-ancestors 'none'");
  }

  private static void send(
      HttpExchange exchange, int code, byte[] bytes, String type, String policy)
      throws IOException {
    exchange.getResponseHeaders().set("Content-Type", type);
    exchange.getResponseHeaders().set("Cache-Control", "no-store");
    exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
    exchange.getResponseHeaders().set("Content-Security-Policy", policy);
    exchange.sendResponseHeaders(code, bytes.length);
    exchange.getResponseBody().write(bytes);
  }
}
