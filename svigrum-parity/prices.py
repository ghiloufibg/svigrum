"""Writes the price list of svigrum-metrics, and costs to check it with, from the reference.

Run it with the reference's Python: python prices.py
"""

import json
import random
from pathlib import Path

import litellm
from headroom.pricing import counterfactual
from headroom.pricing.counterfactual import CacheMix, long_context_threshold, long_context_tier
from headroom.proxy.savings import ItemMeasure, compute_savings_record

MODULE = Path(__file__).parent.parent / "svigrum-metrics/src"
FIELDS = (
    "input_cost_per_token",
    "cache_read_input_token_cost",
    "cache_creation_input_token_cost",
    "cache_creation_input_token_cost_above_1hr",
    "output_cost_per_token",
)
CATALOG = json.loads(
    (Path(litellm.__file__).parent / "model_prices_and_context_window_backup.json").read_text()
)


def price(row, field, suffix=""):
    value = row.get(field + suffix)
    return "" if value is None else f"{value * 1e6:.6f}".rstrip("0").rstrip(".")


def rows():
    found = {}
    for provider in ("openai", "anthropic", "github_copilot"):
        for name, row in CATALOG.items():
            short = name.removeprefix("github_copilot/")
            if (
                row.get("litellm_provider") != provider
                or row.get("mode") not in ("chat", "responses")
                or "/" in short
                or ":" in short
                or row.get("input_cost_per_token") is None
                or any(word in short for word in ("audio", "realtime", "image", "search"))
            ):
                continue
            tier = long_context_tier(row)
            found.setdefault(
                short,
                [short, str(int(row.get("prompt_cache_min_tokens") or 1024))]
                + [price(row, field) for field in FIELDS]
                + ([str(tier[0])] + [price(row, f, tier[1]) for f in FIELDS] if tier else [""] * 6),
            )
    return [found[name] for name in sorted(found)]


def cases(names):
    chance = random.Random(5)
    for _ in range(400):
        name = chance.choice(names)
        openai = not name.startswith("claude")
        shared = chance.choice([0, 300, 5_000, 90_000, 260_000])
        fresh = chance.choice([50, 2_000, 30_000])
        old_saved = int(shared * chance.choice([0, 0, 0.3, 2]))
        new_saved = int(fresh * chance.choice([0, 0.4, 3]))
        billed = int((shared + fresh) * chance.uniform(0.8, 1.4))
        read = int(billed * chance.choice([0, 0.5, 0.95])) if shared else 0
        write = 0 if openai else int((billed - read) * chance.choice([0, 0.9]))
        hour = int(write * chance.choice([0, 1]))
        usage = CacheMix(read, write - hour, hour, write, billed - read - write)
        if chance.random() < 0.1:
            usage = None
        measure = ItemMeasure(shared + fresh, old_saved, new_saved, shared, 0)
        # The reference uses one size for all models here, but knows the right one.
        counterfactual.LONG_CONTEXT_THRESHOLD_TOKENS = long_context_threshold(name)
        record = compute_savings_record(
            measure, usage, model=name, provider="openai" if openai else "anthropic"
        )
        if not record.priced:
            continue
        counts = [0] * 4 if usage is None else [usage.uncached, read, write - hour, hour]
        yield [
            name,
            shared + fresh + old_saved + new_saved,
            old_saved + new_saved,
            fresh + new_saved,
            new_saved,
            *counts,
            f"{record.saved_usd:.12f}",
            f"{record.actual_input_cost_usd:.12f}",
        ]


def write(path, header, lines):
    path.parent.mkdir(parents=True, exist_ok=True)
    text = "\n".join("\t".join(map(str, line)) for line in lines)
    path.write_text(header + text + "\n", encoding="utf-8")


table = rows()
write(
    MODULE / "main/resources/io/github/ghiloufibg/svigrum/metrics/prices.tsv",
    "# Dollars per million tokens, from LiteLLM. Written by svigrum-parity/prices.py.\n"
    "# model, smallest prompt that is cached, then input, cache read, cache write, cache write\n"
    "# for an hour and output; the size of a long prompt, and the same prices for those\n",
    table,
)
known = [
    row[0]
    for row in table
    if CATALOG.get(row[0], {}).get("cache_read_input_token_cost") is not None
    and (row[0].startswith("gpt") or CATALOG[row[0]].get("cache_creation_input_token_cost"))
]
write(MODULE / "test/resources/costs.tsv", "", cases(known))
