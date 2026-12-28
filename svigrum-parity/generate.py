"""Records what the pinned Headroom answers, for the parity tests.

Usage: python generate.py [--cases N] [--seed N] [--out FOLDER] [NAME...]

Needs `pip install headroom-ai==0.46.0`. The same arguments always give the same files.
"""

import argparse
import dataclasses
import gzip
import json
import os
import pathlib
import random
import re
import types

import corpus_json
import corpus_logs
import corpus_messages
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


def _router(grouped=False, marker=True):
    from headroom.config import ReadLifecycleConfig, RelevanceScorerConfig
    from headroom.transforms import content_router as router

    return router.ContentRouter(
        router.ContentRouterConfig(
            enable_kompress=False,
            enable_html_extractor=False,
            lossless_then_lossy=True,
            relevance=RelevanceScorerConfig(tier="bm25"),
            read_lifecycle=ReadLifecycleConfig(enabled=False),
            search_group_by_file=grouped,
            ccr_inject_marker=marker,
        )
    )


def _user_query(messages):
    from headroom.utils import extract_user_query

    return extract_user_query(messages)


def messages(rng):
    from headroom.providers.openai import OpenAITokenCounter

    class Tokenizer:
        count_text = OpenAITokenCounter("gpt-4o").count_text

    given = corpus_messages.conversation(rng, rng.random() < 0.5)
    start = rng.choice([0, 0, len(given) - 1, rng.randrange(len(given))])
    store = _stored()
    result = _router().apply(
        given,
        Tokenizer(),
        context=_user_query(given),
        frozen_message_count=start,
        prefix_replay_guaranteed=True,
        compress_user_messages=True,
        compress_system_messages=False,
        protect_recent=0,
        protect_analysis_context=True,
        min_tokens_to_compress=10,
        min_chars_for_block_compression=25,
    )
    text = json.dumps(result.messages)
    return {"messages": given, "start": start}, {
        "messages": result.messages,
        "originals": _originals(store, text),
    }


def items(rng):
    from headroom.providers.openai import OpenAIProvider
    from headroom.proxy.handlers.openai import OpenAIHandlerMixin
    from headroom.transforms import compression_units as units
    from headroom.transforms import content_router as router

    class Handler(OpenAIHandlerMixin):
        openai_provider = OpenAIProvider()
        openai_pipeline = [_router()]
        config = types.SimpleNamespace(mode="cache")

    def compress(unit, **options):
        """Leaves out two things that Svigrum refuses for every tool, and the reference allows."""
        marked = router.CCR_RETRIEVAL_MARKER_RE.search
        result = original(unit, **options)
        lossy = result.strategy in {s.value for s in router.ContentRouter.LOSSY_UNMARKED_STRATEGIES}
        lost = result.modified and (
            result.router_result.unrecoverable_sections or (lossy and not marked(result.compressed))
        )
        refused = marked(unit.text) or (unit.role == "tool" and lost)
        return dataclasses.replace(result, modified=False) if refused else result

    given = corpus_messages.items(rng)
    store = _stored()
    original = units.compress_unit_with_router
    units.compress_unit_with_router = compress
    try:
        updated = Handler()._compress_openai_responses_live_text_units_with_router(
            {"input": given}, model="gpt-5", request_id=""
        )[0]["input"]
    finally:
        units.compress_unit_with_router = original
    return {"items": given}, {"items": updated, "originals": _originals(store, json.dumps(updated))}


def route(rng):
    from headroom.transforms import content_router as router

    grouped, marker = rng.random() < 0.3, rng.random() < 0.85
    text = corpus_texts.text(rng)
    words = [w for w in re.findall("[A-Za-z]+", text) if len(w) > 3] or ["none"]
    question = rng.choice(["", corpus_search.context(rng), " ".join(rng.choices(words, k=3))])
    bias = rng.choice([1.0, 1.0, 1.5, 0.7])
    store = _stored()
    result = _router(grouped, marker).compress(text, context=question, bias=bias)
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


def tokens(rng):
    import tiktoken

    signs = ["é", "漢字", "A漢b", "ǅ", "\u0301", "e\u0301", "'s", "'LL", "'re", "'x", " ", "  ", "\n", "\r\n", "\t", "\u00a0", "\u3000", "/", "//\n", "12345", "٣٤", "Ⅷ", "½", "🎉", "👩‍💻", "ʰ", "HTMLParser", "camelCase", "Ünit", "ÀB", "\u001c", "\u0085", "\u200b", "==", "x" * 300, "=" * 200, "aB" * 90, "漢" * 150]
    text = "".join(rng.choice(signs) for _ in range(rng.randint(1, 30)))
    if rng.random() < 0.5:
        text = rng.choice([corpus_logs.log, corpus_search.search, corpus_search.diff, corpus_texts.text])(rng) + text
    return {"input": text}, {
        "counts": [
            len(tiktoken.get_encoding(name).encode_ordinary(text)) for name in ("cl100k_base", "o200k_base")
        ]
    }


def tools(rng):
    from headroom.proxy.tool_schema_compaction import compact_tools

    names = ["title", "description", "$schema", "query", "examples", "properties", "items", "default", "readOnly"]
    texts = ["Runs  a\n command.", " title ", "a\u3000b\u00a0c", "x", "\\n"]

    def schema(depth):
        if depth == 0 or rng.random() < 0.2:
            return rng.choice([rng.choice(texts), 1, 2.5, True, None, [], {}])
        if rng.random() < 0.2:
            return [schema(depth - 1) for _ in range(rng.randint(0, 3))]
        return {name: schema(depth - 1) for name in rng.sample(names, rng.randint(1, 5))}

    listed = [
        {"type": "function", "name": f"tool{i}", "description": rng.choice(texts), "parameters": schema(5)}
        for i in range(rng.randint(1, 4))
    ]
    payload, _, _, _ = compact_tools({"tools": listed})
    return {"tools": listed}, {"tools": payload["tools"]}


def volatile(rng):
    import uuid

    from headroom.transforms.cache_aligner import detect_volatile_content

    digits = "0123456789abcdef"
    words = [
        "Today", "is", "well-known", "T-shirt", "2025-12-09", "2025-13-01", "2025-12-09T10:11:12Z",
        "2025-12-09T10:11:12.123+02:00", "20251209T101112", "2025-W50-2", "2025-12-9", "10:11", "a.b.c",
        "2025-12-09T25:00", "1.2.3", "node-v22.0.0-linux", "abcd.efgh.ijkl", "headers.payload.signature",
        str(uuid.UUID(int=rng.getrandbits(128))), "".join(rng.choices(digits, k=rng.choice([31, 32, 40, 64]))),
        "x" * 32, "-" * 36, "2025-12-09 10:11", "v2025-12-09",
    ]
    text = " ".join(rng.choice(["", "(", '"', "**"]) + w + rng.choice(["", ".", ")", ",", "**"]) for w in rng.choices(words, k=rng.randint(1, 12)))
    return {"input": text}, {"kinds": [finding.label for finding in detect_volatile_content(text)]}


GENERATORS = {
    "command": command,
    "config": config,
    "content": content,
    "crush": crush,
    "diff": diff,
    "items": items,
    "log": log,
    "messages": messages,
    "parts": parts,
    "passages": passages,
    "route": route,
    "search": search,
    "table": table,
    "text": text,
    "tokens": tokens,
    "tools": tools,
    "volatile": volatile,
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
    os.environ["HEADROOM_DEDUPE"] = "1"
    os.environ["HEADROOM_PROTECT_READS"] = "1"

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
