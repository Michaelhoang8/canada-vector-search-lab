# Third-party notices

The repository's MIT licence applies to its original code and documentation. It does not replace the licences below.

- **Government of Canada catalogue metadata:** [Open Government Licence – Canada](https://open.canada.ca/en/open-government-licence-canada). Contains information licensed under the Open Government Licence – Canada. The retained source metadata identifies `ca-ogl-lgo` for every package. The publisher does not endorse this project. Source links and exact frozen response hashes are in `data/source-manifest.json`.
- **intfloat/multilingual-e5-small:** model card declares **MIT**. [Pinned model revision](https://huggingface.co/intfloat/multilingual-e5-small/tree/614241f622f53c4eeff9890bdc4f31cfecc418b3). Weights and tokenizer are downloaded from that exact revision and individually SHA-256 verified against `config/model-lock.json`; they are not redistributed here. The committed vectors are derived using that model. Read the publisher's model card and terms before further reuse.
- **Apache Lucene 10.3.1 and Apache Maven:** Apache License 2.0. [Lucene](https://lucene.apache.org/) · [Maven](https://maven.apache.org/). Lucene dependencies retain their distribution notices in packaged artifacts. The custom query subclass calls Lucene's public/protected APIs; it does not claim to implement a new ANN algorithm. `SmallWorld.java` is separate, and uses no library: it follows Y. Malkov and D. Yashunin, "Efficient and robust approximate nearest neighbor search using Hierarchical Navigable Small World graphs", 2016.
- **Climate Crisis and Onest:** SIL Open Font License 1.1, texts in `warmer/page`.
- **scikit-learn:** BSD 3-Clause, used to lay the dots out flat.
- **Jackson:** Apache License 2.0. [Project](https://github.com/FasterXML/jackson).
- **ONNX Runtime:** MIT. [Project](https://github.com/microsoft/onnxruntime).
- **Hugging Face Tokenizers:** Apache License 2.0. [Project](https://github.com/huggingface/tokenizers).
- **NumPy:** BSD 3-Clause. [Project](https://numpy.org/).
- **JUnit:** Eclipse Public License 2.0. **pytest:** MIT. **Playwright:** Apache License 2.0. These are testing dependencies, not government data sources.

Benchmark queries, synthetic unit vectors, deliberately edited/deleted documents and injected failures are authored evaluation fixtures. They are identified separately from original publisher metadata throughout the repository.
