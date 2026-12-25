package ca.searchlab;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.IntPredicate;

/**
 * Finds the nearest points without looking at most of them, by asking for directions.
 *
 * <p>This is a hierarchical navigable small world (Malkov and Yashunin, 2016) written from scratch.
 * Every point knows a few neighbours. A few points also sit on upper layers, where the neighbours
 * are far apart. A search takes long hops up there, then short ones down below, always towards
 * whoever is closest.
 */
public final class SmallWorld {
  static final int NEIGHBOURS = 12, WIDTH = 120;

  /** Someone met on the way, and how warm it was there. Warmest first; ties go to the lower ID. */
  record Met(int id, int warmth) implements Comparable<Met> {
    public int compareTo(Met other) {
      return warmth != other.warmth
          ? Integer.compare(other.warmth, warmth)
          : Integer.compare(id, other.id);
    }
  }

  /** The nearest found, how many points were looked at, and the way there. */
  record Found(List<Met> nearest, int looked, List<Integer> path) {}

  final byte[] points;
  final int size, count;
  final int[] level;
  final int[][][] links; // point, layer, neighbours
  int entry = -1;

  SmallWorld(byte[] points, int size) {
    this.points = points;
    this.size = size;
    count = points.length / size;
    level = new int[count];
    links = new int[count][][];
    for (int id = 0; id < count; id++) add(id);
  }

  int warmth(int a, byte[] query, int at) {
    int sum = 0;
    for (int i = 0; i < size; i++) sum += points[a * size + i] * query[at + i];
    return sum;
  }

  private int warmth(int a, int b) {
    return warmth(a, points, b * size);
  }

  /** About 1 point in 12 gets a layer above, 1 in 144 gets two. The same every time. */
  static int layerOf(int id) {
    long x = (id + 1) * 0x9E3779B97F4A7C15L;
    x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
    x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
    double even = ((x ^ (x >>> 31)) >>> 11) * 0x1.0p-53;
    return (int) (-Math.log(1 - even) / Math.log(NEIGHBOURS));
  }

  private void add(int id) {
    level[id] = layerOf(id);
    links[id] = new int[level[id] + 1][0];
    if (entry < 0) {
      entry = id;
      return;
    }
    int at = entry;
    for (int layer = level[entry]; layer > level[id]; layer--)
      at = beam(points, id * size, List.of(at), 1, layer, new boolean[count], null).get(0).id;
    List<Integer> from = List.of(at);
    for (int layer = Math.min(level[id], level[entry]); layer >= 0; layer--) {
      var near = beam(points, id * size, from, WIDTH, layer, new boolean[count], null);
      links[id][layer] = choose(near, NEIGHBOURS);
      for (int other : links[id][layer]) {
        int[] theirs = Arrays.copyOf(links[other][layer], links[other][layer].length + 1);
        theirs[theirs.length - 1] = id;
        int most = layer == 0 ? 2 * NEIGHBOURS : NEIGHBOURS;
        if (theirs.length > most) {
          var all = new ArrayList<Met>();
          for (int each : theirs) all.add(new Met(each, warmth(other, each)));
          all.sort(null);
          theirs = choose(all, most);
        }
        links[other][layer] = theirs;
      }
      from = near.stream().map(Met::id).toList();
    }
    if (level[id] > level[entry]) entry = id;
  }

  /** Prefer neighbours in different directions: skip one that's closer to a neighbour already kept. */
  private int[] choose(List<Met> near, int most) {
    var kept = new ArrayList<Integer>();
    for (Met one : near) {
      if (kept.size() == most) break;
      if (kept.stream().allMatch(other -> warmth(one.id, other) < one.warmth)) kept.add(one.id);
    }
    return kept.stream().mapToInt(i -> i).toArray();
  }

  /** Walk one layer, keeping the warmest few places open. Stops when nowhere left to try is warmer. */
  private List<Met> beam(
      byte[] query, int at, List<Integer> from, int width, int layer, boolean[] seen, int[] looked) {
    var tryNext = new PriorityQueue<Met>();
    var best = new PriorityQueue<Met>(java.util.Collections.reverseOrder());
    for (int id : from) {
      if (seen[id]) continue;
      seen[id] = true;
      var met = new Met(id, warmth(id, query, at));
      if (looked != null) looked[0]++;
      tryNext.add(met);
      best.add(met);
    }
    while (!tryNext.isEmpty()) {
      Met here = tryNext.poll();
      if (best.size() >= width && here.compareTo(best.peek()) > 0) break;
      for (int id : links[here.id][layer]) {
        if (seen[id]) continue;
        seen[id] = true;
        var met = new Met(id, warmth(id, query, at));
        if (looked != null) looked[0]++;
        if (best.size() < width || met.compareTo(best.peek()) < 0) {
          tryNext.add(met);
          best.add(met);
          if (best.size() > width) best.poll();
        }
      }
    }
    var out = new ArrayList<>(best);
    out.sort(null);
    return out;
  }

  /** The nearest {@code want} to a query, keeping {@code width} places open at the end. */
  Found find(byte[] query, int want, int width, IntPredicate allowed) {
    int[] looked = {0};
    var path = new ArrayList<Integer>();
    int at = entry;
    path.add(at);
    for (int layer = level[entry]; layer > 0; layer--) {
      // Upper layers are plain hot and cold: go to the warmest neighbour until there isn't one.
      int warm = warmth(at, query, 0);
      if (layer == level[entry]) looked[0]++;
      for (boolean moved = true; moved; ) {
        moved = false;
        int next = at;
        for (int id : links[at][layer]) {
          int there = warmth(id, query, 0);
          looked[0]++;
          if (there > warm || (there == warm && id < next)) {
            next = id;
            warm = there;
          }
        }
        if (next != at) {
          at = next;
          path.add(at);
          moved = true;
        }
      }
    }
    var near = beam(query, 0, List.of(at), width, 0, new boolean[count], looked);
    var nearest = near.stream().filter(m -> allowed.test(m.id)).limit(want).toList();
    if (!nearest.isEmpty() && nearest.get(0).id != at) path.add(nearest.get(0).id);
    return new Found(nearest, looked[0], path);
  }

  /** The right answer, from looking at every point. */
  List<Met> all(byte[] query, int want, IntPredicate allowed) {
    var out = new ArrayList<Met>();
    for (int id = 0; id < count; id++) if (allowed.test(id)) out.add(new Met(id, warmth(id, query, 0)));
    out.sort(null);
    return out.subList(0, want);
  }

  byte[] point(int id) {
    return Arrays.copyOfRange(points, id * size, (id + 1) * size);
  }

  /** How it does on every sixth page: find the ten most like it, not counting itself. */
  String score() {
    int[] widths = {1, 2, 5, 10, 20, 50, 100, 200};
    var rows = new ArrayList<String>();
    var samples = new ArrayList<String>();
    int pages = (count + 5) / 6;
    var right = new ArrayList<List<Integer>>();
    for (int id = 0; id < count; id += 6) {
      int self = id;
      right.add(all(point(id), 10, i -> i != self).stream().map(Met::id).toList());
    }
    for (int width : widths) {
      long found = 0, looked = 0;
      int nearest = 0;
      for (int id = 0; id < count; id += 6) {
        int self = id;
        // One place more than asked for, because the page itself takes one up.
        var result = find(point(id), 10, width + 1, i -> i != self);
        var truth = right.get(id / 6);
        found += result.nearest.stream().filter(m -> truth.contains(m.id)).count();
        if (!result.nearest.isEmpty() && result.nearest.get(0).id == truth.get(0)) nearest++;
        looked += result.looked;
        if (id % 594 == 0)
          samples.add(
              "[" + id + "," + width + "," + result.looked + "," + result.nearest.stream().map(Met::id).toList() + "," + result.path + "]");
      }
      rows.add(
          "{\"width\":" + width + ",\"found\":" + found + ",\"first\":" + nearest + ",\"looked\":" + looked + "}");
    }
    return "{\"pages\":" + pages + ",\"widths\":[" + String.join(",", rows) + "],\"samples\":[" + String.join(",", samples) + "]}\n";
  }

  /** Who knows whom, for the page: one list for each layer. */
  String map() {
    var layers = new ArrayList<String>();
    for (int layer = 0; layer <= level[entry]; layer++) {
      var rows = new ArrayList<String>();
      for (int id = 0; id < count; id++)
        if (level[id] >= layer)
          rows.add((layer == 0 ? "" : "\"" + id + "\":") + Arrays.toString(links[id][layer]).replace(" ", ""));
      layers.add(layer == 0 ? "[" + String.join(",", rows) + "]" : "{" + String.join(",", rows) + "}");
    }
    return "{\"entry\":" + entry + ",\"layers\":[" + String.join(",", layers) + "]}\n";
  }

  static void write(Path root) throws IOException {
    Path folder = root.resolve("warmer");
    var world = new SmallWorld(Files.readAllBytes(folder.resolve("points.bin")), 384);
    Files.writeString(folder.resolve("map.json"), world.map());
    Files.writeString(folder.resolve("results.json"), world.score().replace(", ", ","));
  }

  public static void main(String[] args) throws IOException {
    write(Path.of(args.length > 0 ? args[0] : "."));
  }
}
