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


def _router(grouped=False, marker=True, kompress=False):
    from headroom.config import ReadLifecycleConfig, RelevanceScorerConfig
    from headroom.transforms import content_router as router

    return router.ContentRouter(
        router.ContentRouterConfig(
            enable_kompress=kompress,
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


def magika(rng):
    """Detection and routing with the model as the first detector."""
    from headroom.transforms import content_router

    os.environ["HEADROOM_DETECT_BACKEND"] = "rust"
    try:
        arguments, output = route(rng)
        kind = described(content_router._detect_content(arguments["input"]))
    finally:
        os.environ["HEADROOM_DETECT_BACKEND"] = "python"
    if content_router._detect_native_unhealthy or content_router._detect_panic_warned:
        raise RuntimeError("The model could not be used")
    return arguments, {"kind": kind, **output}


def words(rng):
    """The tokens that the model behind Kompress reads."""
    from headroom.transforms import kompress_compressor

    tokenizer = kompress_compressor._load_kompress(kompress_compressor.HF_MODEL_ID, "auto")[1]
    signs = ["é", "e\u0301", "漢字", "ﬁ", "\u1100\u1161", "'s", "'LL", "don't", "x's!", "12345", "٣٤", "½", "🎉", "👩‍💻", "[CLS]", "[MASK]", "<|endoftext|>", "|||IP_ADDRESS|||", "||||||", "\u200b", "\u0085", "Ġ", "x" * 300, "=" * 90, "aB" * 700, "\ufeff", "…"]
    text = rng.choice([corpus_texts.english, corpus_texts.text])(rng)
    given = text.split()[: rng.choice([1, 40, 350])] or ["x"]
    for _ in range(rng.choice([0, 3, 30])):
        given[rng.randrange(len(given))] = "".join(rng.choices(signs, k=rng.randint(1, 3))) or "x"
    given = " ".join(given).split()
    encoded = tokenizer(given, is_split_into_words=True, truncation=True, max_length=512)
    return {"words": given}, {
        "tokens": encoded["input_ids"],
        "words": [-1 if word is None else word for word in encoded.word_ids()],
    }


_embedder = None


def sentences(rng):
    """How the model that finds memories reads a text, and what it makes of it."""
    global _embedder
    from headroom.memory.adapters.embedders import OnnxLocalEmbedder

    if _embedder is None:
        _embedder = OnnxLocalEmbedder()
        _embedder._load_model()
    signs = ["é", "e\u0301", "漢字", "ﬁ", "İ", "ß", "Å", "don't", "x_y", "12.5", "٣٤", "½", "🎉", "\u200b", "\u0085", "\x07", "\ufffd", "“q”", "$1", "x" * 101, "y" * 100, "\ufeff", "…", "ひらがな", "각"]
    text = rng.choice([corpus_texts.english, corpus_texts.text])(rng)[: rng.choice([20, 200, 5000])]
    words = text.split(" ")
    for _ in range(rng.choice([0, 3, 30])):
        words[rng.randrange(len(words))] = "".join(rng.choices(signs, k=rng.randint(1, 3)))
    text = " ".join(words).strip() or "x"
    encoded = _embedder._tokenizer.encode(text)
    tokens = [token for token, used in zip(encoded.ids, encoded.attention_mask) if used]
    vector = _embedder._embed_single(text)
    return {"text": text}, {"tokens": tokens, "vector": [round(float(x), 5) for x in vector]}


def kompress(rng):
    """Routing with the model that shortens prose."""
    text = rng.choice([corpus_texts.english, corpus_texts.english, corpus_texts.text])(rng)
    if rng.random() < 0.15:
        text += "\n<system-reminder>\nNever say never\n</system-reminder>\n" + corpus_texts.english(rng)
    router = _router(kompress=True)
    router._get_kompress().preload(allow_download=True)
    store = _stored()
    result = router.compress(text)
    return {"input": text, "query": "", "bias": 1.0, "marker": True}, {
        "text": result.compressed,
        "strategy": result.strategy_used.value,
        "steps": result.strategy_chain,
        "tokens": [result.total_original_tokens, result.total_compressed_tokens],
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


def steering(rng):
    from headroom.proxy import output_savings, output_shaper
    from headroom.proxy.output_verbosity_policy import steering_text

    block = steering_text(rng.randint(1, 4))
    texts = ["Fix it", " ", "", "Fix it\n\n" + block, block, "You are an agent.\n\n", "a " + block + "\n\nb", "naïve 漢"]

    def content(kind):
        if rng.random() < 0.5:
            return rng.choice(texts)
        parts = [{"type": kind, "text": rng.choice(texts)} for _ in range(rng.randint(0, 3))]
        if rng.random() < 0.3:
            parts.append({"type": rng.choice(["image", "input_image", "input_file", "document"]), "url": "x"})
        return parts

    def result():
        block = {"type": "tool_result", "tool_use_id": "t", "content": "ok"}
        return block | ({"is_error": rng.random() < 0.5} if rng.random() < 0.5 else {})

    kind = rng.choice(["chat", "responses", "anthropic"])
    model = rng.choice(["gpt-5", "claude-sonnet-4-5", "claude-opus-4", "o3", "Claude-Haiku-4"])
    body = {"model": model}
    if rng.random() < 0.5:
        body["tools"] = [{"name": "bash"}]
    if kind == "responses":
        if rng.random() < 0.7:
            body["instructions"] = rng.choice(texts)
        items = [
            {"role": "user", "content": content("input_text")},
            {"type": "message", "role": "user", "content": content("input_text")},
            {"type": "function_call", "call_id": "c", "name": "bash", "arguments": "{}"},
            {"type": "function_call_output", "call_id": "c", "output": "ok"},
            {"type": "reasoning", "summary": []},
            {"type": "message", "role": "assistant", "content": [{"type": "output_text", "text": "a"}]},
            {"type": "item_reference", "id": "x"},
            {"type": "input_text", "text": rng.choice(texts)},
        ]
        body["input"] = rng.choice(texts) if rng.random() < 0.2 else rng.choices(items, k=rng.randint(1, 5))
        if rng.random() < 0.3:
            body[rng.choice(["conversation", "session_id"])] = rng.choice(["abc", "auto", {"id": "d"}, {"x": 1}])
        if rng.random() < 0.3:
            body["metadata"] = {rng.choice(["session_id", "thread_id", "other"]): rng.choice(["abc", "auto"])}
    else:
        messages = [
            {"role": "user", "content": content("text")},
            {"role": "assistant", "content": "a"},
            {"role": "user", "content": [result() for _ in range(rng.randint(1, 3))]},
            {"role": "tool", "tool_call_id": "c", "content": "ok"},
        ]
        if kind == "chat":
            messages.append({"role": rng.choice(["system", "developer"]), "content": content("text")})
        elif rng.random() < 0.8:
            body["system"] = content("text")
        body["messages"] = rng.choices(messages, k=rng.randint(1, 5))
    level, share, tokens = rng.randint(0, 4), rng.choice([0, 0.1, 0.5, 1]), rng.choice([1999, 2000, 9000, 32000, 200000])
    arguments = json.loads(json.dumps({"format": kind, "body": body, "level": level, "share": share, "tokens": tokens}))
    # Repeated messages must not be the same object, since steering changes them in place.
    body = json.loads(json.dumps(body))
    key = output_savings.conversation_key_from_body(body)
    turn = (
        output_shaper.classify_openai_responses_input(body["input"])
        if kind == "responses"
        else output_shaper.classify_turn(body["messages"])
    )
    group = output_savings.stratum_key(
        turn_kind=turn.value, input_tokens=tokens, model=model, has_tools=bool(body.get("tools"))
    )
    shape = {
        "chat": output_shaper.shape_openai_chat_request,
        "responses": output_shaper.shape_openai_responses_request,
        "anthropic": output_shaper.shape_request,
    }[kind]
    shape(body, output_shaper.OutputShaperSettings(enabled=True, verbosity_level=level))
    held = output_savings.assign_arm(key, share) == "control"
    return arguments, {"key": key, "group": group, "held": held, "body": body}


def outputs(rng):
    from headroom.proxy.output_savings import SavingsLedger

    ledger, answers = SavingsLedger(), []
    count = rng.choice([4, 12, 40, 80])
    noise = rng.choice([5, 60, 400])
    for conversation in range(count):
        held = rng.random() < 0.5
        for _ in range(rng.randint(1, 4)):
            group = rng.choice(["a", "a", "a", "b", "c" if held else "d"])
            tokens = max(0, int(rng.gauss(500 if held else 400, noise)))
            answers.append({"held": held, "group": group, "tokens": tokens, "conversation": str(conversation)})
            ledger.record("control" if held else "treatment", group, tokens, str(conversation))
    estimate = ledger.best_estimate()
    rounded = lambda value: str(round(value * 1000))
    return {"answers": answers}, {
        "estimate": [rounded(v) for v in (estimate.tokens_saved, estimate.pct, estimate.ci_low_pct, estimate.ci_high_pct)]
        if estimate.kind == "measured"
        else []
    }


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
    "kompress": kompress,
    "log": log,
    "magika": magika,
    "messages": messages,
    "outputs": outputs,
    "parts": parts,
    "passages": passages,
    "route": route,
    "search": search,
    "sentences": sentences,
    "steering": steering,
    "table": table,
    "text": text,
    "tokens": tokens,
    "tools": tools,
    "volatile": volatile,
    "words": words,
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
