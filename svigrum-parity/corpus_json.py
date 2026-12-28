"""Random JSON documents: tables, logs, time series, search results, lists and nested strings."""

import base64
import json

WORDS = (
    "user session cache request token index build deploy worker queue storage network payment "
    "invoice report service gateway login profile upload parser schema metric replica shard"
).split()
MESSAGES = [
    "Connection established to upstream host",
    "Request completed successfully in time",
    "error: connection refused by the database server",
    "Cache miss for the requested key, loading",
    "Health check passed for all replicas",
]
NAMES = ["Zoé", "李雷", "Ana 😀", "O'Neil", 'quote " inside', "comma, inside", "line\nbreak", ""]


def sentence(rng, low=3, high=12):
    return " ".join(rng.choice(WORDS) for _ in range(rng.randint(low, high)))


def number(rng):
    return rng.choice(
        [
            rng.randint(-5, 5),
            rng.randint(0, 10**6),
            round(rng.random(), 3),
            round(rng.gauss(50, 10), 2),
            rng.randint(10**18, 10**21),
        ]
    )


def blob(rng):
    kind = rng.randint(0, 3)
    if kind == 0:
        return base64.b64encode(rng.randbytes(rng.choice([150, 200, 960, 5000]))).decode()
    if kind == 1:
        rows = "".join(f"<p class='{rng.choice(WORDS)}'>{sentence(rng)}</p>" for _ in range(8))
        return f"<div>{rows}</div>"
    if kind == 2:
        return sentence(rng, 40, 80)
    return "x" * rng.choice([255, 256, 257, 300])


def uuid(rng):
    digits = rng.randbytes(16).hex()
    return "-".join([digits[:8], digits[8:12], digits[12:16], digits[16:20], digits[20:]])


def table(rng, size):
    makers = {
        "id": lambda i: i + 1,
        "uuid": lambda i: uuid(rng),
        "name": lambda i: f"{rng.choice(WORDS)}-{i}",
        "person": lambda i: rng.choice(NAMES),
        "status": lambda i: "active" if rng.random() < 0.95 else rng.choice(["failed", "idle"]),
        "value": lambda i: number(rng),
        "ratio": lambda i: round(rng.random(), 2),
        "flag": lambda i: rng.random() < 0.5,
        "nothing": lambda i: rng.choice([None, None, "null", 1]),
        "text": lambda i: sentence(rng),
        "same": lambda i: "constant",
        "owner": lambda i: {"id": i % 4, "team": rng.choice(WORDS)},
        "tags": lambda i: rng.sample(WORDS, rng.randint(0, 3)),
        "parts": lambda i: [{"k": rng.choice(WORDS), "n": j} for j in range(rng.randint(0, 3))],
        "steps": lambda i: [{"k": rng.choice(WORDS), "n": j} for j in range(rng.randint(2, 4))],
        "any": lambda i: rng.choice([1, "1", "true", "word", 2.5, None, [1], {"a": 1}, "[x"]),
        "blob": lambda i: blob(rng) if rng.random() < 0.5 else "short",
        "inner": lambda i: json.dumps({"rows": list(range(rng.randint(1, 30)))}),
        "a.b": lambda i: i,
    }
    chosen = rng.sample(sorted(makers), rng.randint(1, 7))
    gaps = rng.choice([0, 0, 0.1, 0.5])
    rows = []
    for i in range(size):
        row = {name: makers[name](i) for name in chosen if rng.random() >= gaps}
        if rng.random() < 0.02:
            row[rng.choice(WORDS)] = sentence(rng)
        if gaps and rng.random() < 0.05:
            row = dict(reversed(row.items()))
        rows.append(row)
    return rows


def logs(rng, size):
    messages = MESSAGES if rng.random() < 0.6 else [sentence(rng, 4, 9) for _ in range(size)]
    levels = ["INFO"] * 30 + ["WARN", "ERROR"]
    return [
        {"level": rng.choice(levels), "message": rng.choice(messages), "line": i * 7}
        for i in range(size)
    ]


def series(rng, size):
    jump = rng.randint(1, size)
    step = rng.choice([0, 0, 40, 200])
    start = rng.choice([1_700_000_000, 1_700_000_000_000])
    dates = rng.random() < 0.3
    return [
        {
            "time": f"2026-01-{i % 28 + 1:02}T10:00:00Z" if dates else start + i * 60,
            "load": round(rng.gauss(20, 2) + (step if i > jump else 0), 2),
        }
        for i in range(size)
    ]


def described(rng, size):
    """Logs or a time series whose rows hold a long text, so that a table saves little."""
    rows = logs(rng, size) if rng.random() < 0.5 else series(rng, size)
    return [row | {"details": sentence(rng, 18, 35)} for row in rows]


def results(rng, size):
    scores = [round(rng.random(), 3) for _ in range(size)]
    if rng.random() < 0.7:
        scores.sort(reverse=True)
    return [
        {"title": sentence(rng), "score": score, "url": f"https://{rng.choice(WORDS)}.example.com/{i}"}
        for i, score in enumerate(scores)
    ]


def kinds(rng, size):
    makers = [
        lambda: {"type": "click", "x": rng.randint(0, 99), "y": rng.randint(0, 99)},
        lambda: {"type": "error", "code": rng.randint(400, 599), "reason": sentence(rng)},
        lambda: {"type": "view", "page": rng.choice(WORDS), "seconds": rng.randint(1, 60), "ok": True},
    ]
    return [rng.choice(makers)() for _ in range(size)]


def strings(rng, size):
    pool = [sentence(rng, 1, 6) for _ in range(rng.choice([4, 20, size]))]
    items = [rng.choice(pool) for _ in range(size)]
    if rng.random() < 0.4:
        items[rng.randrange(size)] = "build failed: " + sentence(rng)
    if rng.random() < 0.3:
        items[rng.randrange(size)] = sentence(rng, 30, 60)
    return items


def numbers(rng, size):
    jump = rng.randint(0, size)
    return [
        rng.choice([i, i, round(rng.gauss(0, 1), 3)]) + (100 if i > jump else 0) for i in range(size)
    ]


def mixed(rng, size):
    items = []
    for i in range(size):
        items.append(
            rng.choice(
                [i, sentence(rng, 1, 3), {"id": i, "v": sentence(rng, 1, 2)}, None, True, [i], 0.5]
            )
        )
    return items


ARRAYS = [table, table, table, table, logs, series, described, described, results, kinds, strings, numbers, mixed]


def array(rng):
    return rng.choice(ARRAYS)(rng, rng.choice([3, 5, 8, 9, 12, 20, 30, 40, 60, 120]))


def document(rng):
    shape = rng.randint(0, 9)
    if shape < 6:
        value = array(rng)
    elif shape < 8:
        value = {
            "total": rng.randint(1, 100),
            rng.choice(WORDS): array(rng),
            "meta": {"items": array(rng), "note": rng.choice([blob(rng), sentence(rng)])},
        }
    elif shape == 8:
        value = {"output": json.dumps(array(rng)), "exit": 0}
    else:
        value = [array(rng) for _ in range(rng.randint(1, 6))]
    text = json.dumps(value, ensure_ascii=rng.random() < 0.5, indent=rng.choice([None, None, 2]))
    if rng.random() < 0.1:
        text = text.replace("0", "0E1", 1)
    if rng.random() < 0.03:
        text = text.replace('"id"', '"same"')
    if rng.random() < 0.02:
        text = text[:-1]
    return text


def question(rng):
    return rng.choice(
        [
            "",
            "",
            sentence(rng, 1, 5),
            "why did it fail? show the first error",
            f"what is the latest value of {rng.choice(WORDS)}-{rng.randint(0, 40)}",
            f"look up '{rng.choice(WORDS)}' and 1000{rng.randint(0, 9)}",
            f"open {rng.choice(WORDS)}.example.com, e.g. for ana@example.com",
        ]
    )
