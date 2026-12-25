// The same search as SmallWorld.java, for the page. It keeps notes of the way, so it can be drawn.
export const SIZE = 384;

export function warmth(points, id, query) {
  let sum = 0;
  for (let i = 0, at = id * SIZE; i < SIZE; i++) sum += points[at + i] * query[i];
  return sum;
}
const first = (a, b) => b.warmth - a.warmth || a.id - b.id; // warmest first; ties go to the lower ID

/** Put one in a sorted list. */
function insert(list, met) {
  let lo = 0, hi = list.length;
  while (lo < hi) {
    const mid = (lo + hi) >> 1;
    if (first(list[mid], met) < 0) lo = mid + 1;
    else hi = mid;
  }
  list.splice(lo, 0, met);
}

/** The nearest `want` to a query, keeping `width` places open. `steps` says where it stood and who it asked. */
export function find(points, map, query, want, width, allowed = () => true) {
  let at = map.entry, looked = 1, here = warmth(points, at, query);
  const path = [at], steps = [{ at, warmth: here, asked: [], layer: map.layers.length - 1 }];
  for (let layer = map.layers.length - 1; layer > 0; layer--)
    for (let moved = true; moved; ) {
      moved = false;
      let next = at;
      const asked = [];
      for (const id of map.layers[layer][at]) {
        const there = warmth(points, id, query);
        looked++;
        asked.push([id, there]);
        if (there > here || (there === here && id < next)) [next, here] = [id, there];
      }
      steps.push({ at, warmth: warmth(points, at, query), asked, layer });
      if (next !== at) {
        path.push((at = next));
        moved = true;
      }
    }
  const start = { id: at, warmth: warmth(points, at, query) }, seen = new Set([at]), open = [start], best = [start];
  looked++;
  while (open.length) {
    const now = open.shift();
    if (best.length >= width && first(now, best.at(-1)) > 0) break;
    const asked = [];
    for (const id of map.layers[0][now.id]) {
      if (seen.has(id)) continue;
      seen.add(id);
      const met = { id, warmth: warmth(points, id, query) };
      looked++;
      asked.push([id, met.warmth]);
      if (best.length < width || first(met, best.at(-1)) < 0) {
        insert(open, met);
        insert(best, met);
        if (best.length > width) best.pop();
      }
    }
    steps.push({ at: now.id, warmth: now.warmth, asked, layer: 0 });
  }
  const nearest = best.filter((m) => allowed(m.id)).slice(0, want);
  if (nearest.length && nearest[0].id !== at) path.push(nearest[0].id);
  return { nearest, looked, path, steps };
}

/** The right answer, from looking at every point. */
export function all(points, query, want, allowed = () => true) {
  const out = [];
  for (let id = 0; id < points.length / SIZE; id++) if (allowed(id)) out.push({ id, warmth: warmth(points, id, query) });
  return out.sort(first).slice(0, want);
}
