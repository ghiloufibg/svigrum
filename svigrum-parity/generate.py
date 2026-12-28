"""Records what the pinned Headroom answers, for the parity tests.

Usage: python generate.py [--cases N] [--seed N] [--out FOLDER] [NAME...]

Needs `pip install headroom-ai==0.46.0`. The same arguments always give the same files.
"""

import argparse
import gzip
import json
import pathlib
import random
import re

import corpus_json
import corpus_logs
import corpus_search

VERSION = "0.46.0"


def log(rng):
    from headroom._core import LogCompressor, LogCompressorConfig

    text = corpus_logs.log(rng)
    marker = rng.random() < 0.8
    bias = rng.choice([1.0, 1.0, 1.5, 0.5])
    result = LogCompressor(LogCompressorConfig(enable_ccr=marker)).compress(text, bias)
    return {"input": text, "marker": marker, "bias": bias}, {
        "text": result.compressed,
        "key": result.cache_key,
    }


def search(rng):
    from headroom._core import SearchCompressor, SearchCompressorConfig

    text, context = corpus_search.search(rng), corpus_search.context(rng)
    grouped, marker = rng.random() < 0.3, rng.random() < 0.8
    bias = rng.choice([1.0, 1.0, 1.5, 0.5])
    config = SearchCompressorConfig(group_by_file=grouped, enable_ccr=marker)
    result = SearchCompressor(config).compress(text, context, bias)
    return {
        "input": text,
        "context": context,
        "grouped": grouped,
        "marker": marker,
        "bias": bias,
    }, {"text": result.compressed, "key": result.cache_key}


def diff(rng):
    from headroom._core import DiffCompressor, DiffCompressorConfig

    text, context, marker = corpus_search.diff(rng), corpus_search.context(rng), rng.random() < 0.8
    result = DiffCompressor(DiffCompressorConfig(enable_ccr=marker)).compress(text, context)
    return {"input": text, "context": context, "marker": marker}, {
        "text": result.compressed,
        "key": result.cache_key,
    }


def text(rng):
    from headroom._core import TextCrusher

    prose, context = corpus_search.prose(rng), corpus_search.context(rng)
    ratio = rng.choice([0.5, 0.3, 0.8])
    result = TextCrusher().compress(prose, context, ratio)
    return {"input": prose, "context": context, "ratio": ratio}, {"text": result.compressed}


def crush(rng):
    from headroom._core import SmartCrusher, SmartCrusherConfig

    document, question = corpus_json.document(rng), corpus_json.question(rng)
    marker, lossless = rng.random() < 0.8, rng.random() < 0.2
    bias = rng.choice([1.0, 1.0, 1.5, 0.5])
    crusher = SmartCrusher(SmartCrusherConfig(enable_ccr_marker=marker, lossless_only=lossless))
    result = crusher.crush(document, question, bias)
    keys = sorted(set(re.findall("<<ccr:([0-9a-f]+)", result.compressed)))
    return {
        "input": document,
        "query": question,
        "marker": marker,
        "lossless": lossless,
        "bias": bias,
    }, {"text": result.compressed, "originals": {key: crusher.ccr_get(key) for key in keys}}


GENERATORS = {"crush": crush, "log": log, "search": search, "diff": diff, "text": text}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cases", type=int, default=150)
    parser.add_argument("--seed", type=int, default=1)
    parser.add_argument(
        "--out", type=pathlib.Path, default=pathlib.Path(__file__).parent / "corpus"
    )
    parser.add_argument("names", nargs="*", default=sorted(GENERATORS))
    options = parser.parse_args()

    import importlib.metadata

    installed = importlib.metadata.version("headroom-ai")
    if installed != VERSION:
        parser.error(f"headroom-ai {VERSION} is needed, not {installed}")

    options.out.mkdir(parents=True, exist_ok=True)
    for name in options.names:
        rng = random.Random(f"{name}-{options.seed}")
        lines = []
        for _ in range(options.cases):
            arguments, output = GENERATORS[name](rng)
            lines.append(json.dumps({"in": arguments, "out": output}, ensure_ascii=False))
        content = ("\n".join(lines) + "\n").encode()
        path = options.out / f"{name}.jsonl.gz"
        path.write_bytes(gzip.compress(content, mtime=0))
        print(f"{path}: {options.cases} cases, {path.stat().st_size} bytes")


if __name__ == "__main__":
    main()
