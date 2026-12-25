const D = JSON.parse(document.getElementById('data').textContent), P = D.pages;
const points = Int8Array.from(atob(document.getElementById('points').textContent), (c) => c.charCodeAt(0));
const $ = (id) => document.getElementById(id);
const say = (n) => n.toLocaleString('en');
const calm = matchMedia('(prefers-reduced-motion: reduce)').matches;
const N = P.titles.length;

const RAMP = [[188, 221, 245], [226, 226, 244], [255, 208, 196], [255, 146, 116], [255, 75, 34]];
function shade(t) {
  const x = Math.max(0, Math.min(0.9999, t)) * (RAMP.length - 1), i = Math.floor(x), f = x - i;
  return `rgb(${RAMP[i].map((a, k) => Math.round(a + (RAMP[i + 1][k] - a) * f))})`;
}

// ---- one search, drawn a step at a time
let query, self = -1, run, best, low, shown = 0, timer, c, W, H;
const heat = (w) => Math.max(0, (w - low) / (best[0].warmth - low)) ** 1.6;
const X = (id) => 14 + (P.flat[id * 2] / 1000) * (W - 28), Y = (id) => 14 + (P.flat[id * 2 + 1] / 1000) * (H - 28);

function size() {
  const dpr = Math.min(devicePixelRatio, 2);
  W = $('map').clientWidth;
  H = $('map').clientHeight;
  $('map').width = W * dpr;
  $('map').height = H * dpr;
  c = $('map').getContext('2d');
  c.setTransform(dpr, 0, 0, dpr, 0, 0);
}
function dot(id, r, colour, ring) {
  c.beginPath();
  c.arc(X(id), Y(id), r, 0, 7);
  c.fillStyle = colour;
  c.fill();
  if (ring) {
    c.strokeStyle = '#16213d';
    c.lineWidth = ring;
    c.stroke();
  }
}
function draw() {
  c.clearRect(0, 0, W, H);
  c.fillStyle = '#c9d3e2';
  for (let id = 0; id < N; id++) c.fillRect(X(id) - 1, Y(id) - 1, 2, 2);
  const now = run.steps[Math.min(shown, run.steps.length - 1)], done = shown >= run.steps.length;
  const met = new Map();
  let top = run.steps[0], trail = [run.steps[0].at], looked = 1;
  for (const s of run.steps.slice(0, shown + 1)) {
    for (const [id, w] of s.asked) met.set(id, w);
    met.set(s.at, s.warmth);
    looked += s.asked.length;
    if (s.warmth > top.warmth || (s.layer > 0 && s.at !== trail.at(-1))) trail.push(s.at);
    if (s.warmth >= top.warmth) top = s;
  }
  if (!done) {
    c.lineWidth = 1.2;
    for (const [id, w] of now.asked) {
      c.strokeStyle = shade(heat(w));
      c.beginPath();
      c.moveTo(X(now.at), Y(now.at));
      c.lineTo(X(id), Y(id));
      c.stroke();
    }
  }
  for (const [id, w] of [...met].sort((a, b) => a[1] - b[1])) dot(id, 3.2 + 2.4 * heat(w), shade(heat(w)), 0.7);
  if (done && run.nearest[0]) trail.push(run.nearest[0].id);
  c.strokeStyle = '#16213d';
  c.lineWidth = 3;
  c.lineJoin = 'round';
  c.beginPath();
  for (const id of trail) c.lineTo(X(id), Y(id));
  c.stroke();
  dot(trail[0], 5, '#16213d');
  if (done) for (const m of run.nearest.slice(1)) dot(m.id, 6, shade(heat(m.warmth)), 1.6);
  if (self >= 0) dot(self, 6, '#fff', 3);
  const at = done ? run.nearest[0].id : now.at;
  dot(at, 11, shade(done ? 1 : heat(now.warmth)), 3.5);
  const t = done ? heat(run.nearest[0].warmth) : heat(top.warmth);
  $('top').style.setProperty('--heat', shade(t * 0.94));
  $('top').style.setProperty('--year', Math.round(1979 + 41 * t));
  const words = ['Freezing', 'Cold', 'Not so cold', 'Warm', 'Warmer', 'Hot'];
  const hit = run.nearest[0]?.warmth === best[0].warmth;
  $('feel').textContent = done ? (hit ? 'Boiling. Found it' : 'Warm, but not it') : words[Math.min(5, Math.floor(t * 6))];
  $('count').textContent = `Looked at ${say(done ? run.looked : Math.min(looked, run.looked))} of ${say(N)}` + (done && !hit ? '. There’s a warmer one it walked past.' : '');
  const list = done ? run.nearest : [{ id: now.at, warmth: now.warmth }];
  $('found').replaceChildren(
    ...list.slice(0, 5).map((m) => {
      const li = document.createElement('li'), a = document.createElement('a');
      li.style.setProperty('--c', shade(heat(m.warmth)));
      a.href = `https://open.canada.ca/data/en/dataset/${P.packages[m.id]}`;
      a.target = '_blank';
      a.rel = 'noreferrer';
      a.textContent = P.titles[m.id].length > 110 ? P.titles[m.id].slice(0, 108) + '…' : P.titles[m.id];
      li.append(a);
      return li;
    }),
  );
}
function step() {
  draw();
  if (shown >= run.steps.length) return;
  const upper = run.steps[shown].layer > 0;
  shown++;
  timer = setTimeout(step, upper ? 620 : Math.max(60, 420 - shown * 14));
}
function look(play) {
  clearTimeout(timer);
  const ok = (id) => id !== self;
  best = all(points, query, 10, ok);
  // "Freezing" is how unlike your question an ordinary page is.
  const any = [];
  for (let id = 3; id < N; id += 41) any.push(warmth(points, id, query));
  low = any.sort((a, b) => a - b)[Math.floor(any.length * 0.35)];
  run = find(points, D.map, query, 10, 10 + (self >= 0), ok);
  shown = play && !calm ? 0 : run.steps.length;
  step();
}
P.questions.forEach((q, i) => $('question').add(new Option(q.text, i)));
$('question').add(new Option('Pages like the dot you picked', 'dot'));
$('question').lastElementChild.hidden = true;
$('question').onchange = () => {
  if ($('question').value === 'dot') return;
  self = -1;
  query = P.questions[$('question').value].vector;
  look(true);
};
$('go').onclick = () => look(true);
$('skip').onclick = () => {
  clearTimeout(timer);
  shown = run.steps.length;
  draw();
};
$('map').onclick = (e) => {
  const box = $('map').getBoundingClientRect(), x = e.clientX - box.left, y = e.clientY - box.top;
  let near = 0, gap = 1e9;
  for (let id = 0; id < N; id++) {
    const d = (X(id) - x) ** 2 + (Y(id) - y) ** 2;
    if (d < gap) [near, gap] = [id, d];
  }
  self = near;
  query = points.subarray(near * SIZE, (near + 1) * SIZE);
  $('question').lastElementChild.hidden = false;
  $('question').lastElementChild.textContent = `Pages like “${P.titles[near].slice(0, 60)}”`;
  $('question').value = 'dot';
  look(true);
};

// ---- places kept open
const W10 = D.score.widths.filter((w) => w.width >= 10);
$('width').max = W10.length - 1;
$('width').oninput = () => {
  const w = W10[$('width').value], found = w.found / D.score.pages, asked = w.looked / D.score.pages;
  $('open').textContent = `Keep ${w.width} places open`;
  $('right').textContent = found.toFixed(found > 9.94 ? 2 : 1);
  $('asked').textContent = say(Math.round(asked));
  $('worth').textContent = `That’s ${((100 * asked) / N).toFixed(asked / N < 0.1 ? 1 : 0)}% of them. Checking all 6,000 would always get ten.`;
};
$('width').oninput();

// ---- two languages
const T = P.twins;
$('twins').textContent = `Every page here comes in English and in French. Take an English one and look for the closest of the ${say(T.pages)} French ones. ${Math.round((100 * T.first) / T.pages)}% of the time, it’s the same page in the other language. It’s in the top ten ${Math.round((100 * T.ten) / T.pages)}% of the time. Nobody told it which goes with which.`;
{
  const pairs = [];
  for (let i = 0; i + 1 < P.questions.length; i += 2) {
    const [a, b] = [P.questions[i], P.questions[i + 1]].map((q) => all(points, q.vector, 10).map((m) => m.id));
    pairs.push([i, a.filter((id) => b.includes(id)).length, a, b]);
  }
  pairs.sort((x, y) => y[1] - x[1]);
  const [i, , a, b] = pairs[0], line = (html) => Object.assign(document.createElement('p'), { innerHTML: '', textContent: html });
  $('pair').append(
    line(`“${P.questions[i].text}” finds “${P.titles[a[0]]}”.`),
    line(`“${P.questions[i + 1].text}” finds “${P.titles[b[0]]}”.`),
    line(`Over all ${pairs.length} questions, asking in French gives ${(pairs.reduce((s, p) => s + p[1], 0) / pairs.length).toFixed(1)} of the same ten pages, on average.`),
  );
}
$('notes').innerHTML = `The pages are descriptions of 6,000 datasets from <a href="https://open.canada.ca/">open.canada.ca</a>, the first 6,000 in order of ID. They’re a slice, not all of them. A language model (multilingual-e5-small) turned each into 384 numbers, so that similar ones come out close. It read only the first 128 tokens or so, and “closest” means closest to that model, which isn’t always the page you’d pick. The dots are squashed flat to draw them, so some neighbours look far apart; the search never uses the flat picture. Its method is called HNSW, and it’s written from scratch here. The averages come from looking for the ten most like each of ${say(D.score.pages)} pages. Contains information licensed under the Open Government Licence – Canada.`;

let ready = false;
new ResizeObserver(() => {
  size();
  if (ready) draw();
}).observe($('map'));
size();
query = P.questions[0].vector;
ready = true;
look(true);
