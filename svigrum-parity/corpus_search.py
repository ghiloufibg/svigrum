"""Synthetic grep outputs, diffs and prose."""

from corpus_logs import path, sentence, word

CODE = [
    "def {0}({1}):", "    return {0}.{1}", "raise {0}Error('{1} failed')", "# TODO fix {0}",
    "// NOTE: {0} is important", "logger.warning('{0}')", "import {0}", "x = '{0}:12:{1}'",
    "", "{0}-12-{1}", "error: {0}", "const {0} = {1};", "password = {0}", "数据处理 {0} 失败",
]


def code(rng):
    return rng.choice(CODE).format(word(rng), word(rng))


def context(rng):
    return rng.choice(["", sentence(rng), f"fix the {word(rng)} ERROR in {word(rng)}", "数据处理"])


def search(rng):
    names = [
        rng.choice(["", "", "C:\\", "/abs/", "my-2-dir/"])
        + path(rng, rng.choice(["py", "rs", "java", "h", "md"]))
        for _ in range(rng.choice([1, 3, 10, 25]))
    ] + ["Makefile", "a-12-b/c.py", "dir with space/x.py"]
    lines = []
    for _ in range(rng.choice([5, 30, 150, 400])):
        name = rng.choice(names) if rng.random() < 0.7 else names[0]
        number = rng.choice([rng.randint(1, 900), rng.randint(0, 9), f"0{rng.randint(1, 9)}"])
        separator = "-" if rng.random() < 0.15 else ":"
        lines.append(f"{name}{separator}{number}{separator}{code(rng)}")
        roll = rng.random()
        if roll < 0.04:
            lines.append(rng.choice(["--", "", sentence(rng), f"{name}:{code(rng)}", "10 matches"]))
        elif roll < 0.07:
            lines.append(f"  {lines[-1]}")
        elif roll < 0.1:
            lines.append(lines[-1])
    return "\n".join(lines)


def diff(rng):
    lines = [f"commit {rng.getrandbits(80):x}", "", sentence(rng), ""] if rng.random() < 0.4 else []
    for _ in range(rng.choice([1, 2, 6, 26])):
        name = path(rng, "py")
        combined = rng.random() < 0.1
        lines.append(f"diff --cc {name}" if combined else f"diff --git a/{name} b/{name}")
        old, new = f"--- a/{name}", f"+++ b/{name}"
        kind = rng.random()
        if kind < 0.08:
            lines.append(f"new file mode {rng.choice(['100644', '100755'])}")
            old = "--- /dev/null"
        elif kind < 0.14:
            lines.append("deleted file mode 100755")
            new = "+++ /dev/null"
        elif kind < 0.2:
            lines += ["similarity index 90%", f"rename from {name}", "rename to b.py"]
        elif kind < 0.24:
            lines += ["index 1..2", f"Binary files a/{name} and b/{name} differ"]
            continue
        lines += ["index 12ab..34cd 100644", old, new]
        at = 1
        for _ in range(rng.choice([1, 2, 4, 16])):
            at += rng.randint(3, 90)
            lines += hunk(rng, at, combined)
        if rng.random() < 0.1:
            lines += ["-- ", "2.43.0", ""]
    return "\n".join(lines)


def in_parent(line, column):
    return line[column] == "-" if "-" in line[:2] else line[column] != "+"


def hunk(rng, at, combined):
    signs = [" ", " ", " ", "+", "-"] if not combined else ["  ", "  ", "  ", "+ ", " -", "++", "--"]
    body = []
    while len(body) < rng.randint(2, 40):
        body += [rng.choice(signs) + code(rng)] * 1
        if rng.random() < 0.5:
            body += [signs[0] + code(rng) for _ in range(rng.randint(1, 12))]
    if rng.random() < 0.1:
        body.append("\\ No newline at end of file")
    if rng.random() < 0.1:
        body = [line for line in body if line[0] == " "] or [signs[0]]
    heading = rng.choice(["", f" def {word(rng)}():"])
    changes = [line for line in body if not line.startswith("\\")]
    if combined:
        first, second = (sum(in_parent(line, column) for line in changes) for column in (0, 1))
        new = sum(1 for line in changes if "-" not in line[:2])
        return [f"@@@ -{at},{first} -{at},{second} +{at},{new} @@@{heading}", *body]
    old = sum(1 for line in changes if line[0] != "+")
    new = sum(1 for line in changes if line[0] != "-")
    if rng.random() < 0.05:
        new = max(0, new - 2)
    left = f"{at}" if old == 1 else f"{at},{old}"
    right = f"{at}" if new == 1 else f"{at},{new}"
    if rng.random() < 0.05:
        body = [line[1:] if line == " " else line for line in body]
    return [f"@@ -{left} +{right} @@{heading}", *body]


def prose(rng):
    parts = []
    for _ in range(rng.choice([3, 8, 40, 150])):
        text = " ".join(
            rng.choice(
                [word(rng), word(rng), word(rng), "Ok", "v1.2", "HTTP", "os.path", "(Error)", "ÉTÉ",
                 "well-known", "x=1", "123456", "123e4567-e89b-12d3-a456-426614174000", "½", "straße"]
            )
            for _ in range(rng.choice([1, 3, 12, 25]))
        ).replace("数据", "data")
        parts.append(text + rng.choice([". ", "! ", "? ", "\n", ".\n\n", "...  ", ", "]))
        if rng.random() < 0.1:
            parts.append(rng.choice(parts))
    return "".join(parts)
