package ca.searchlab;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.en.EnglishAnalyzer;
import org.apache.lucene.analysis.fr.FrenchAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.QueryTimeout;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.*;
import org.apache.lucene.search.knn.KnnCollectorManager;

/** Exact oracle and Lucene retrieval share only the input vectors and predicate contract. */
final class SearchEngine {
  static final double TIE_EPSILON = 1e-7;
  static final Comparator<Hit> BEST_FIRST =
      Comparator.comparingDouble(Hit::score).reversed().thenComparing(Hit::id);

  record Hit(String id, double score) {}

  record Filter(String language, String organization) {
    Filter {
      if (language == null
          || organization == null
          || !List.of("any", "en", "fr").contains(language)
          || organization.length() > 100
          || (!organization.isEmpty() && !organization.matches("[a-zA-Z0-9_-]+"))) {
        throw new IllegalArgumentException("Invalid filter");
      }
    }

    boolean matches(Corpus.Entry entry) {
      return (language.equals("any") || entry.language().equals(language))
          && (organization.isEmpty() || entry.organization().equals(organization));
    }

    Query lucene() {
      var query = new BooleanQuery.Builder();
      if (!language.equals("any"))
        query.add(new TermQuery(new Term("language", language)), BooleanClause.Occur.FILTER);
      if (!organization.isEmpty())
        query.add(
            new TermQuery(new Term("organization", organization)), BooleanClause.Occur.FILTER);
      return language.equals("any") && organization.isEmpty() ? null : query.build();
    }
  }

  record Request(
      String text, float[] vector, Filter filter, int k, int candidates, int visitLimit) {
    Request {
      Corpus.validateVector(vector);
      vector = vector.clone();
      if (text == null
          || text.isBlank()
          || text.length() > 500
          || filter == null
          || k < 1
          || k > 50
          || candidates < k
          || candidates > 512
          || visitLimit < 64) throw new IllegalArgumentException("Invalid search contract");
    }
  }

  record Exact(List<Hit> hits, Map<String, Double> scores, double milliseconds) {}

  final Corpus corpus;
  final IndexSearcher searcher;

  SearchEngine(Corpus corpus, IndexSearcher searcher) {
    this.corpus = corpus;
    this.searcher = searcher;
  }

  static double dot(float[] a, float[] b) {
    // Deliberately does not call Lucene VectorUtil. Float inputs, double accumulation.
    double total = 0;
    for (int i = 0; i < a.length; i++) total += (double) a[i] * b[i];
    return total;
  }

  Exact exact(Request request) {
    long started = System.nanoTime();
    var heap = new PriorityQueue<Hit>(BEST_FIRST.reversed());
    var scores = new HashMap<String, Double>();
    for (Corpus.Entry entry : corpus.entries) {
      if (!request.filter.matches(entry)) continue;
      double score = dot(request.vector, entry.vector());
      scores.put(entry.id(), score);
      Hit hit = new Hit(entry.id(), score);
      if (heap.size() < request.k) heap.add(hit);
      else if (BEST_FIRST.compare(hit, heap.peek()) < 0) {
        heap.remove();
        heap.add(hit);
      }
    }
    return new Exact(heap.stream().sorted(BEST_FIRST).toList(), scores, millis(started));
  }

  Map<String, Object> compare(Request request) throws IOException {
    Exact exact = exact(request);
    var trace =
        new TraceQuery(
            request.vector, request.candidates, request.filter.lucene(), request.visitLimit);
    long annStarted = System.nanoTime();
    TopDocs candidates = searcher.search(trace, request.candidates);
    var approximate = new ArrayList<Hit>();
    for (ScoreDoc candidate : candidates.scoreDocs) {
      String id = searcher.storedFields().document(candidate.doc).get("id");
      Corpus.Entry entry = corpus.byId.get(id);
      if (entry == null || !request.filter.matches(entry))
        throw new IllegalStateException("Index/source or filter disagreement");
      approximate.add(new Hit(id, dot(request.vector, entry.vector())));
    }
    approximate.sort(BEST_FIRST);
    approximate = new ArrayList<>(approximate.subList(0, Math.min(request.k, approximate.size())));
    double annMs = millis(annStarted);
    long lexicalStarted = System.nanoTime();
    List<Hit> lexical = lexical(request);
    double lexicalMs = millis(lexicalStarted);
    var result = new LinkedHashMap<String, Object>();
    result.put("query", request.text);
    result.put("filter", request.filter);
    result.put("k", request.k);
    result.put("candidate_pool_target", request.candidates);
    result.put("visit_limit", request.visitLimit);
    result.put("eligible_documents", exact.scores.size());
    result.put("recall_denominator", exact.hits.size());
    result.put("exact", describe(exact.hits));
    result.put("approximate", describe(approximate));
    result.put("lexical", describe(lexical));
    result.put("agreement", agreement(exact, approximate));
    result.put(
        "timing_ms",
        Map.of("exact", exact.milliseconds, "lucene_plus_rerank", annMs, "bm25", lexicalMs));
    result.put("trace", trace.summary(candidates.scoreDocs.length));
    return result;
  }

  static Map<String, Object> agreement(Exact exact, List<Hit> approximate) {
    int denominator = exact.hits.size();
    if (denominator == 0) {
      var empty = new LinkedHashMap<String, Object>();
      empty.put("strict_id_recall", null);
      empty.put("tie_aware_recall", null);
      empty.put("reason", "No eligible documents; recall is undefined, not perfect");
      return empty;
    }
    var selected = new HashSet<String>();
    for (Hit hit : approximate) selected.add(hit.id);
    int overlap = (int) exact.hits.stream().filter(hit -> selected.contains(hit.id)).count();
    double boundary = exact.hits.getLast().score;
    int strictTotal = 0, strictMatches = 0, boundaryMatches = 0, boundaryTotal = 0;
    for (var pair : exact.scores.entrySet()) {
      if (pair.getValue() > boundary + TIE_EPSILON) {
        strictTotal++;
        if (selected.contains(pair.getKey())) strictMatches++;
      } else if (Math.abs(pair.getValue() - boundary) <= TIE_EPSILON) {
        boundaryTotal++;
        if (selected.contains(pair.getKey())) boundaryMatches++;
      }
    }
    int credit = strictMatches + Math.min(denominator - strictTotal, boundaryMatches);
    return Map.of(
        "strict_id_recall",
        (double) overlap / denominator,
        "tie_aware_recall",
        (double) credit / denominator,
        "boundary_cosine",
        boundary,
        "boundary_group_size",
        boundaryTotal,
        "tie_epsilon",
        TIE_EPSILON,
        "strict_matches",
        overlap);
  }

  private List<Map<String, Object>> describe(List<Hit> hits) {
    return hits.stream()
        .map(
            hit -> {
              var row = new LinkedHashMap<String, Object>();
              row.put("id", hit.id);
              row.put("score", hit.score);
              row.put("document", corpus.byId.get(hit.id).metadata());
              return (Map<String, Object>) row;
            })
        .toList();
  }

  private List<Hit> lexical(Request request) throws IOException {
    var terms = new BooleanQuery.Builder();
    for (String language : List.of("en", "fr")) {
      if (!request.filter.language.equals("any") && !request.filter.language.equals(language))
        continue;
      try (Analyzer analyzer =
              language.equals("en") ? new EnglishAnalyzer() : new FrenchAnalyzer();
          var tokens = analyzer.tokenStream("body_" + language, request.text)) {
        var term = tokens.addAttribute(CharTermAttribute.class);
        tokens.reset();
        int count = 0;
        while (tokens.incrementToken() && count++ < 64) {
          terms.add(
              new BoostQuery(new TermQuery(new Term("title_" + language, term.toString())), 2f),
              BooleanClause.Occur.SHOULD);
          terms.add(
              new TermQuery(new Term("body_" + language, term.toString())),
              BooleanClause.Occur.SHOULD);
        }
        tokens.end();
      }
    }
    var query = new BooleanQuery.Builder().add(terms.build(), BooleanClause.Occur.MUST);
    Query filter = request.filter.lucene();
    if (filter != null) query.add(filter, BooleanClause.Occur.FILTER);
    var hits = new ArrayList<Hit>();
    for (ScoreDoc hit : searcher.search(query.build(), request.k).scoreDocs) {
      hits.add(new Hit(searcher.storedFields().document(hit.doc).get("id"), hit.score));
    }
    return hits;
  }

  static double millis(long started) {
    return (System.nanoTime() - started) / 1_000_000.0;
  }

  /** Retains Lucene's adaptive filtered-search behavior, and records actual collector work. */
  static final class TraceQuery extends KnnFloatVectorQuery {
    private final int hardLimit;
    private final List<KnnCollector> collectors = new ArrayList<>();
    private int approximateCalls, exactCalls;
    private long exactIteratorVisits;

    TraceQuery(float[] target, int k, Query filter, int hardLimit) {
      super("vector", target, k, filter);
      this.hardLimit = hardLimit;
    }

    @Override
    protected TopDocs approximateSearch(
        LeafReaderContext context,
        AcceptDocs acceptDocs,
        int visitedLimit,
        KnnCollectorManager manager)
        throws IOException {
      approximateCalls++;
      KnnCollectorManager observed =
          (limit, strategy, leaf) -> {
            KnnCollector collector =
                manager.newCollector(Math.min(limit, hardLimit), strategy, leaf);
            collectors.add(collector);
            return collector;
          };
      return super.approximateSearch(context, acceptDocs, visitedLimit, observed);
    }

    @Override
    protected TopDocs exactSearch(
        LeafReaderContext context, DocIdSetIterator accepted, QueryTimeout timeout)
        throws IOException {
      exactCalls++;
      var counted =
          new DocIdSetIterator() {
            @Override
            public int docID() {
              return accepted.docID();
            }

            @Override
            public int nextDoc() throws IOException {
              int id = accepted.nextDoc();
              if (id != NO_MORE_DOCS) exactIteratorVisits++;
              return id;
            }

            @Override
            public int advance(int target) throws IOException {
              int id = accepted.advance(target);
              if (id != NO_MORE_DOCS) exactIteratorVisits++;
              return id;
            }

            @Override
            public long cost() {
              return accepted.cost();
            }
          };
      return super.exactSearch(context, counted, timeout);
    }

    Map<String, Object> summary(int retained) {
      String route =
          exactCalls > 0
              ? (approximateCalls > 0 ? "HNSW then exact fallback" : "Exact filtered scan")
              : "HNSW";
      if (approximateCalls == 0 && exactCalls == 0) route = "Empty filter";
      return Map.of(
          "route",
          route,
          "approximate_leaf_calls",
          approximateCalls,
          "exact_leaf_calls",
          exactCalls,
          "hnsw_visited_vectors",
          collectors.stream().mapToLong(KnnCollector::visitedCount).sum(),
          "early_terminated_collectors",
          collectors.stream().filter(KnnCollector::earlyTerminated).count(),
          "exact_filter_iterator_visits",
          exactIteratorVisits,
          "retained_candidates",
          retained,
          "counter_scope",
          "Observed Lucene collectors and accepted-filter iterator; not total CPU instructions or"
              + " unique graph nodes across leaves");
    }

    @Override
    public boolean equals(Object other) {
      return super.equals(other)
          && other instanceof TraceQuery trace
          && trace.hardLimit == hardLimit;
    }

    @Override
    public int hashCode() {
      return 31 * super.hashCode() + hardLimit;
    }
  }
}
