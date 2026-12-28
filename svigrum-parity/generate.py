"""Records what the pinned Headroom answers, for the parity tests.

Usage: python generate.py [--cases N] [--seed N] [--out FOLDER] [NAME...]

Needs `pip install headroom-ai==0.46.0`. The same arguments always give the same files.
"""

import argparse
import gzip
import json
import os
import pathlib
import random
import re

import corpus_json
import corpus_logs
import corpus_search
import corpus_texts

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


def described(detection):
    return [detection.content_type.value, round(detection.confidence, 9)]


def content(rng):
    """Everything that depends on one text and nothing else."""
    from headroom.tokenizers.estimator import EstimatingTokenCounter
    from headroom.transforms import content_detector, content_router
    from headroom.transforms import cross_turn_dedup, dense_line_elider, mixed_content  # noqa: F401
    from headroom.transforms.error_detection import content_has_strong_error_indicators
    from headroom.transforms.lossless_compaction import compact_lossless
    from headroom.transforms.tag_protector import protect_tags, restore_tags

    text = corpus_texts.text(rng)
    cleaned, tags = protect_tags(text)
    kinds = ["search", "paths", "log", "diff", "text", "config"]
    dense, count = dense_line_elider.elide_dense_lines(text)
    return {"input": text}, {
        "regex": described(content_detector.detect_content_type(text)),
        "unwrapped": described(content_router._detect_content(text)),
        "folds": [compact_lossless(text, kind) for kind in kinds]
        + [compact_lossless(text, "paths", listing=True)],
        "mixed": mixed_content.is_mixed_content(text),
        "sections": [
            [s.content_type.value, s.language, s.start_line, s.end_line, s.content]
            for s in mixed_content.split_into_sections(text)
        ],
        "tokens": EstimatingTokenCounter().count_text(text),
        "json": [list(span) for span in content_router._protected_json_spans(text)],
        "cleaned": cleaned,
        "restored": restore_tags(cleaned[::-1] + cleaned, tags),
        "dense": [dense, count],
        "errors": content_has_strong_error_indicators(text),
    }


def _stored():
    from headroom.cache.compression_store import get_compression_store, reset_compression_store

    reset_compression_store()
    return get_compression_store()


def _originals(store, text):
    keys = sorted(set(re.findall("(?:<<ccr:|hash=)([0-9a-f]{12,})", text)))
    return {key: store.retrieve(key).original_content for key in keys}


def _file(rng, make, compressor):
    text, question = make(rng), corpus_json.question(rng)
    bias = rng.choice([1.0, 1.0, 1.5, 0.5])
    store = _stored()
    compressed = compressor().compress(text, question, bias).compressed
    return {"input": text, "query": question, "bias": bias}, {
        "text": compressed,
        "originals": _originals(store, compressed),
    }


def table(rng):
    from headroom.transforms.tabular_ingest import TabularCompressor

    make = rng.choice([corpus_texts.csv, corpus_texts.markdown, corpus_texts.fixed])
    return _file(rng, make, TabularCompressor)


def config(rng):
    from headroom.transforms.config_compressor import ConfigCompressor

    make = rng.choice([corpus_texts.toml, corpus_texts.ini, corpus_texts.yaml])
    return _file(rng, make, ConfigCompressor)


def command(rng):
    from headroom.transforms import content_router as router

    text = corpus_texts.command(rng)
    return {"input": text}, {
        "reads": router._is_read_command(text),
        "searches": router._bash_command_is_search(
            text, router.ContentRouterConfig().bash_search_commands
        ),
        "lists": router._bash_command_lists_files(text),
    }


def passages(rng):
    from headroom.transforms.cross_turn_dedup import DedupBlock, dedup_blocks

    given = corpus_texts.passages(rng)
    texts, stats = dedup_blocks([DedupBlock(p["text"], p["message"], p["fixed"]) for p in given])
    return {"passages": given}, {"texts": [t.text for t in texts], "replaced": stats["spans_folded"]}


def parts(rng):
    from headroom.relevance import BM25Scorer
    from headroom.transforms.relevance_split import plan_relevance_split

    text = rng.choice([corpus_logs.log, corpus_search.search, corpus_search.prose])(rng)
    words = [w for w in re.findall("[A-Za-z]+", text) if len(w) > 3] or ["none"]
    question = rng.choice(["", corpus_search.context(rng), " ".join(rng.choices(words, k=3))])
    runs = plan_relevance_split(text, question, BM25Scorer(), threshold=0.25, max_records=0)
    return {"input": text, "query": question}, {"parts": [list(run) for run in runs]}


def route(rng):
    from headroom.config import RelevanceScorerConfig
    from headroom.transforms import content_router as router

    grouped, marker = rng.random() < 0.3, rng.random() < 0.85
    config = router.ContentRouterConfig(
        enable_kompress=False,
        enable_html_extractor=False,
        lossless_then_lossy=True,
        relevance=RelevanceScorerConfig(tier="bm25"),
        search_group_by_file=grouped,
        ccr_inject_marker=marker,
    )
    text = corpus_texts.text(rng)
    words = [w for w in re.findall("[A-Za-z]+", text) if len(w) > 3] or ["none"]
    question = rng.choice(["", corpus_search.context(rng), " ".join(rng.choices(words, k=3))])
    bias = rng.choice([1.0, 1.0, 1.5, 0.7])
    store = _stored()
    result = router.ContentRouter(config).compress(text, context=question, bias=bias)
    lossy = result.strategy_used in router.ContentRouter.LOSSY_UNMARKED_STRATEGIES
    marked = bool(router.CCR_RETRIEVAL_MARKER_RE.search(result.compressed))
    return {
        "input": text,
        "query": question,
        "bias": bias,
        "grouped": grouped,
        "marker": marker,
    }, {
        "text": result.compressed,
        "strategy": result.strategy_used.value,
        "steps": result.strategy_chain,
        "tokens": [result.total_original_tokens, result.total_compressed_tokens],
        "lost": result.compressed != text
        and (result.unrecoverable_sections or (lossy and not marked)),
        "originals": _originals(store, result.compressed),
    }


GENERATORS = {
    "command": command,
    "config": config,
    "content": content,
    "crush": crush,
    "diff": diff,
    "log": log,
    "parts": parts,
    "passages": passages,
    "route": route,
    "search": search,
    "table": table,
    "text": text,
}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cases", type=int, default=150)
    parser.add_argument("--seed", type=int, default=1)
    parser.add_argument(
        "--out", type=pathlib.Path, default=pathlib.Path(__file__).parent / "corpus"
    )
    parser.add_argument("names", nargs="*", default=sorted(GENERATORS))
    options = parser.parse_args()
    os.environ["HEADROOM_DETECT_BACKEND"] = "python"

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
