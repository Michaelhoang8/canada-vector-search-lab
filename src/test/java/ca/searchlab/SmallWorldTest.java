package ca.searchlab;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import org.junit.jupiter.api.Test;

class SmallWorldTest {
  private static SmallWorld made(int count) {
    byte[] points = new byte[count * 16];
    var random = new Random(7);
    for (int i = 0; i < points.length; i++)
      points[i] = (byte) Math.max(-127, Math.min(127, Math.round(random.nextGaussian() * 40)));
    return new SmallWorld(points, 16);
  }

  @Test
  void askingEveryoneAlwaysGetsItRight() {
    var world = made(400);
    for (int id = 0; id < 400; id += 37)
      assertEquals(
          world.all(world.point(id), 10, i -> true),
          world.find(world.point(id), 10, 400, i -> true).nearest());
  }

  @Test
  void itFindsNearlyAllWithoutLookingAtMost() {
    var world = made(5000);
    int found = 0, looked = 0;
    for (int id = 0; id < 5000; id += 50) {
      var right = world.all(world.point(id), 10, i -> true);
      var got = world.find(world.point(id), 10, 80, i -> true);
      found += (int) got.nearest().stream().filter(right::contains).count();
      looked += got.looked();
    }
    assertTrue(found > 900, found + " of 1000");
    assertTrue(looked / 100 < 2000, looked / 100 + " looked at");
  }

  @Test
  void aFilterIsObeyedAndNobodyKnowsTooMany() {
    var world = made(1000);
    assertTrue(
        world.find(world.point(3), 10, 100, i -> i % 2 == 0).nearest().stream()
            .allMatch(m -> m.id() % 2 == 0));
    for (int id = 0; id < 1000; id++) {
      assertTrue(world.links[id][0].length <= 2 * SmallWorld.NEIGHBOURS);
      for (int layer = 1; layer < world.links[id].length; layer++)
        assertTrue(world.links[id][layer].length <= SmallWorld.NEIGHBOURS);
    }
  }

  @Test
  void theCommittedMapAndScoreAreCurrent() throws Exception {
    var world = new SmallWorld(Files.readAllBytes(Path.of("warmer/points.bin")), 384);
    assertEquals(Files.readString(Path.of("warmer/map.json")), world.map());
    assertEquals(
        Files.readString(Path.of("warmer/results.json")), world.score().replace(", ", ","));
  }
}
