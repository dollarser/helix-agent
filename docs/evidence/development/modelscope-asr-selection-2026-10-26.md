# ModelScope offline ASR selection — 2026-10-26

## Inputs and method

Reuse the existing [ASR experiment](../../../scripts/experiments/asr-benchmark/README.md) and its frozen corpus: 20 FLEURS Mandarin test clips (CC-BY-4.0), five synthetic white-noise derivatives, one public JFK English excerpt, three constructed Chinese→English concatenations and two synthetic silence clips. Each model receives the same verified 16 kHz mono PCM; recognizers/streams are fresh per clip, CPU two threads, no microphone or cloud ASR. Strict CER/WER/MER uses the existing scorer; no spelling repair, word deletion or relaxed assertions. One English clip and constructed mixtures do not establish general English/code-switching accuracy. Noise is synthetic, not a real environment recording.

Public model files were enumerated through ModelScope's repository API, fetched at fixed file revisions and checked against its SHA-256/size metadata. Existing sherpa-onnx 1.13.8 host and Android CPU APIs load the selected bytes without installing the author's Python package. Source model metadata identifies `zipformer2`. Operational hashes, raw hypotheses, process measurements and candidate receipts were recorded locally for each run. The experiment and model locks identify the immutable inputs.

The small model card declares Chinese/English and Apache-2.0; it offers FP16 transducer and INT8 CTC files, not an INT8 transducer in the enumerated repository. The medium model and WenetSpeech small also declare Apache-2.0. A Chinese-only CTC repository with unspecified/`other` licensing was not adopted. The separately inspected Paraformer small is an offline/end-of-input candidate, so it does not replace continuous partial recognition here.

First text includes each clip's initial silence and excludes model loading; it is not the author's algorithmic chunk latency. Emulator throughput/load/PSS is not a phone benchmark. Host and Android hypotheses can differ slightly with kernels/platforms.

Adopt **small FP16 transducer** for the quality-oriented bilingual offline fallback and reliable ModelScope delivery. Only the four required files are downloaded; no product model selector, new SDK or automatic cloud→offline fallback is added. The old in-app two-model comparison is replaced by this maintained opt-in experiment.

## Primary sources

- [Author ModelScope small streaming model](https://modelscope.cn/models/pkufool/zipformer-small-streaming), [medium streaming model](https://modelscope.cn/models/pkufool/zipformer-medium-streaming).
- [Author project](https://github.com/pkufool/zipformer), [deployment guidance](https://pkufool.github.io/zipformer/en/deployment/), [model/latency descriptions](https://pkufool.github.io/zipformer/en/models/). Published metrics for different heads/contexts are not substituted for this run.
- [WenetSpeech small ModelScope repository](https://modelscope.cn/models/k2-fsa/icefall-asr-zipformer-wenetspeech-streaming-small).
- [sherpa small online model guidance](https://k2-fsa.github.io/sherpa/onnx/pretrained_models/small-online-models.html).
