# Warmer, colder

Search engines, “more like this” and AI helpers all have the same problem: find the closest match out of thousands or millions, without checking them all. They play a party game. Ask a few neighbours, go to whoever’s warmest, and repeat.

![A search hops across 6,000 dots. The page goes from ice blue to hot orange and the title melts as it gets closer](docs/images/warmer.webp)

**Try it:** download [`warmer/index.html`](warmer/index.html) and open it. It’s one file and works offline, at 4.4 MB.

Pick a question, or click any dot to find pages like it. The 6,000 dots are real descriptions of Government of Canada datasets.

| Places it keeps open | Of the ten closest, found | Pages it looked at |
| --- | --- | --- |
| **10** | **9.6** | **178 of 6,000** |
| 50 | 9.9 | 447 |
| 200 | 10.0 | 1,105 |

So it gets nearly the right answer by looking at 3% of the pages. The method is called HNSW, and it’s written from scratch here in Java, without a library.

It also doesn’t care about the language. Take any English page and look for the closest of 6,000 French ones: 90% of the time, it’s the same page, translated.

## The quick way and the sure way

The other half is a search app over all 12,000 pages, English and French. It runs the same question twice, once checking everything and once asking around with [Apache Lucene](https://lucene.apache.org/), and shows where they disagree.

![The same ten results side by side, with lines joining the ones both ways found](docs/images/search.webp)

- **It shows you when it’s wrong.** With 10 places open it finds 82% of the right pages, with 50 it’s 98%, and one French question gets none of them right at first. That one’s still in there.
- **Two programs agree on the right answer.** One in Java and a separate one in Python, on 300 searches.
- **The list can change while people search.** A new one is built on the side, checked and swapped in all at once. Killed halfway, the old one stays up.
- **Nothing is sent anywhere.** The language model ran on an ordinary computer.

![How often the quick way is right, with a dot for each question](docs/images/trials.webp)

## Run it

You need Java 21 and Python 3.13.

```sh
python scripts/run.py package
python scripts/run.py build
python scripts/run.py serve --port 8841
```

Then open http://127.0.0.1:8841. It downloads Maven if you don’t have it.

The app has 20 questions ready. To ask your own you need the language model, about 487 MB:

```sh
python -m pip install -r requirements.txt
python scripts/embed.py download
python scripts/query.py "freshwater quality monitoring" --output runtime/query.json
python scripts/run.py search --vector-file runtime/query.json
```

<details>
<summary><b>Good to know</b></summary>

- “Right” means closest according to the language model, not what a person would pick. Nobody judged the results by hand.
- The pages are the first 6,000 of 36,314 in order of ID. They’re a slice, not a representative sample.
- The model reads only the first 128 tokens, so it saw just the start of 5,059 of the 12,000 pages.
- The dots are squashed flat to draw them. The search never uses the flat picture.
- For the page, each number in a vector is squeezed into one byte. That changes a few of the closest matches.
- It was timed on one computer that was already warmed up, not on a busy website.
- More: [how it’s built](docs/ARCHITECTURE.md), [how it’s scored](docs/RANKING.md), [how to run it](docs/RUNBOOK.md), [limits](docs/LIMITS.md), [where it’s all from](docs/PROVENANCE.md).

</details>

## Checking it

```sh
python -m pip install -r requirements-dev.txt
python -m pytest -q
python scripts/run.py test
node --test warmer/walk.test.js
python scripts/reference.py reconcile
```

The party game is written in Java and again in JavaScript, and both have to take exactly the same path.

Code: [MIT](LICENSE). Contains information licensed under the [Open Government Licence – Canada](https://open.canada.ca/en/open-government-licence-canada). [The rest](THIRD_PARTY_NOTICES.md).
