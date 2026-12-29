"""Synthetic texts of every kind that the router tells apart, and shell commands."""

import json

import corpus_json
import corpus_logs
import corpus_search
from corpus_logs import path, sentence, word


def rows(rng, make, sizes=(3, 6, 20, 60)):
    return "\n".join(make(rng) for _ in range(rng.choice(sizes)))


def yaml(rng):
    lines = rng.choice([[], ["---"], ["# " + sentence(rng)]])
    for _ in range(rng.choice([3, 8, 30])):
        lines.append(f"{word(rng)}:{rng.choice(['', ' ' + word(rng), ' |', ' >-', ' \"open'])}")
        for _ in range(rng.randint(0, 4)):
            lines.append(
                rng.choice(
                    [
                        f"  {word(rng)}: {word(rng)}",
                        f"  - {word(rng)}",
                        f"  - {word(rng)}: 'a # b'",
                        f"  # {sentence(rng)}",
                        "",
                        "  image: repo/app:1.2",
                    ]
                )
            )
    if rng.random() < 0.3:
        lines += lines[-8:] * 3
    return "\n".join(lines) + rng.choice(["", "\n"])


def toml_value(rng, depth=0):
    kinds = [
        lambda: str(rng.randint(-9, 9999)),
        lambda: rng.choice(["1_000", "0x1F", "0b101", "0o17", "+7", "-0", "007"]),
        lambda: rng.choice(["1.5", "1e6", "6.62e-34", "-0.0", "1_0.5e+3", "123456789012345678.0"]),
        lambda: f'"{word(rng)}"',
        lambda: rng.choice(["'a\\b'", '"tab\\t \\u00e9 \\"q\\""', '"bad \\q"', "'''x\ny'''", '"""\\\n  a"""']),
        lambda: rng.choice(["true", "false", "inf", "-nan"]),
        lambda: rng.choice(
            ["1979-05-27T07:32:00Z", "1979-05-27", "07:32:00.5", "1979-05-27 07:32:00.123456789-07:00",
             "2023-02-30"]
        ),
    ]
    if depth < 2:
        kinds.append(lambda: "[" + ", ".join(toml_value(rng, depth + 1) for _ in range(rng.randint(0, 4))) + "]")
        kinds.append(lambda: "{ " + ", ".join(f"{word(rng)}{i} = {toml_value(rng, depth + 1)}" for i in range(rng.randint(1, 3))) + " }")
    return rng.choice(kinds)()


def toml(rng):
    lines = [f"# {sentence(rng)}", 'title = "x"'] if rng.random() < 0.7 else []
    if rng.random() < 0.5:
        name = word(rng)
        for i in range(rng.choice([2, 10, 40])):
            lines += [f"[[{name}]]", f'name = "{word(rng)}"', f'version = "{i}.0"', f"size = {rng.randint(0, 99)}", ""]
    for i in range(rng.choice([1, 3, 8])):
        lines.append(f"[{word(rng)}{i}{rng.choice(['', '', '.sub', '.\"a b\"', ' '])}]")
        for j in range(rng.randint(1, 5)):
            lines.append(f"{word(rng)}{j}{rng.choice(['', '', '.x'])} = {toml_value(rng)}")
        if rng.random() < 0.3:
            lines += ["", f"# {sentence(rng)}"]
    return "\n".join(lines) + rng.choice(["", "\n"])


def ini(rng):
    lines = ["; " + sentence(rng)] if rng.random() < 0.5 else []
    for i in range(rng.choice([1, 3, 10])):
        lines.append(rng.choice([f"[{word(rng)}{i}]", "[DEFAULT]", f"[{word(rng)} {i}]"]))
        for _ in range(rng.randint(1, 6)):
            lines.append(
                rng.choice(
                    [
                        f"{word(rng)} = {word(rng)}", f"{word(rng)}={sentence(rng)}", f"{word(rng)}: 1",
                        f"    {word(rng)}", "", "# note", f"max size @x = {rng.randint(0, 9)}",
                        "no delimiter here" if rng.random() < 0.1 else "a = b",
                    ]
                )
            )
    return "\n".join(lines)


def cell(rng):
    return rng.choice([word(rng), str(rng.randint(0, 999)), "", f"{rng.random():.3f}", "active", "Paris"])


def csv(rng):
    delimiter = rng.choice([",", ",", "\t", ";", "|"])
    width = rng.choice([1, 2, 4, 8])
    lines = [delimiter.join(f"{word(rng)}{i}" for i in range(width))]
    for _ in range(rng.choice([3, 10, 40, 120])):
        cells = [cell(rng) for _ in range(width)]
        if rng.random() < 0.05:
            cells[0] = f'"a{delimiter}b ""q"""'
        if rng.random() < 0.01:
            cells.append("extra")
        lines.append(delimiter.join(cells))
    return rng.choice(["\n", "\n", "\r\n"]).join(lines) + rng.choice(["", "\n", "\n\n"])


def markdown(rng):
    width = rng.choice([2, 3, 5])
    pipe = rng.choice(["|", "|", ""])

    def row(cells):
        return pipe + " " + " | ".join(cells) + " " + pipe

    lines = [row([f"{word(rng)}{i}" for i in range(width)]), row([rng.choice(["---", ":--:", "--"])] * width)]
    lines += [row([cell(rng) for _ in range(width)]) for _ in range(rng.choice([2, 8, 40]))]
    if rng.random() < 0.3:
        lines = [sentence(rng), ""] + lines
    if rng.random() < 0.2:
        lines.append(rng.choice(["", sentence(rng), "| a \\| b |"]))
    return "\n".join(lines)


def fixed(rng):
    widths = [rng.choice([6, 12, 20]) for _ in range(rng.choice([2, 4, 6]))]
    lines = [
        "  ".join(
            (f"{word(rng)[:5]}{i}" if row == 0 else cell(rng))[:w].ljust(w) for i, w in enumerate(widths)
        )
        for row in range(rng.choice([4, 6, 30]))
    ]
    return "\n".join(line.rstrip() if rng.random() < 0.8 else line for line in lines)


CODE = {
    "py": ["import os", "from a import b", "def f(x):", "    return x + 1", "class A:", "    @property", "", "x = 1  # c"],
    "js": ["const a = 1;", "import x from 'y';", "function f() {", "  return a => {", "}", "export default a;", ""],
    "ts": ["interface A {", "  a: string;", "}", "type B = A;", "const x: number = 1;", ": string", ""],
    "go": ["package main", "import (", "func (a *A) B() {", "type T struct {", "\treturn nil", "}", ""],
    "java": ["package a.b;", "public class A {", "  @Override", "  private int x;", "}", "import a.B;", ""],
    "rs": ["use a::b;", "pub fn f() -> u8 {", "#[test]", "impl A {", "    let x = 1;", "}", ""],
    "cs": ["using System;", "namespace A.B", "public class C", "  public int X { get; set; }", "{", "}"],
    "php": ["<?php", "namespace A\\B;", "use A\\C;", "public function f($x) {", "$this->x = 1;", "}"],
}


def code(rng):
    return rows(rng, lambda r: r.choice(CODE[language]), (4, 12, 50)) if (language := rng.choice(sorted(CODE))) else ""


def html(rng):
    parts = ["<!DOCTYPE html>", "<html>", "<head><title>x</title></head>", "<body class='a'>"]
    body = [f"<{t}>{sentence(rng)}</{t}>" for t in rng.choices(["div", "p", "span", "section", "li"], k=rng.choice([2, 6, 30]))]
    return "\n".join(rng.choice([parts, parts[1:], []]) + body)


def git_status(rng):
    lines = [rng.choice(["On branch main", "HEAD detached at abc123", "HEAD detached from x"])]
    if rng.random() < 0.6:
        lines += ["Your branch is up to date with 'origin/main'.", ""]
    for title, entry in [
        ("Changes to be committed:", "\tnew file:   {}"),
        ("Changes not staged for commit:", "\tmodified:   {}"),
        ("Untracked files:", "\t{}"),
    ]:
        if rng.random() < 0.6:
            lines += [title, '  (use "git add <file>..." to update)']
            lines += [entry.format(path(rng, "py")) for _ in range(rng.randint(0, 9))]
            lines.append("")
    return "\n".join(lines)


def paths(rng):
    folders = [rng.choice(["", "./", "/", "../"]) + "/".join(word(rng) for _ in range(rng.randint(1, 4))) for _ in range(3)]
    lines = sorted(f"{rng.choice(folders)}/{word(rng)}{i}.py" for i in range(rng.choice([2, 10, 60])))
    if rng.random() < 0.2:
        lines.insert(rng.randrange(len(lines)), rng.choice(["", "with space/x", "plain"]))
    text = "\n".join(lines) + rng.choice(["", "\n"])
    return text.replace("/", "\\") if rng.random() < 0.3 else text


def tagged(rng):
    name = rng.choice(["system-reminder", "thinking", "Tool:x", "div", "output", "a_b"])
    inner = rng.choice([sentence(rng), f"<{name}>{sentence(rng)}</{name}>", '<x a=">" b=\'"\'/>', "<y>", "</z>"])
    close = f"</{name}>" if rng.random() < 0.85 else rng.choice(["", f"</{name} ", f"</{name}\n>"])
    extra = " {{HEADROOM_TAG_0}} {{HEADROOM_TAG_" if rng.random() < 0.1 else ""
    return f"{sentence(rng)}{extra}\n<{name} k=\"v>\">\n{inner}\n{close}\n{sentence(rng)}"


def dense(rng):
    letters = rng.choice(["abcdefXYZ0123;(){}=,é", "abcdefXYZ0123;)}=,/é+-*", "abcXYZ0123+/"])
    line = "".join(rng.choices(letters, k=rng.choice([250, 400, 1500, 4000])))
    if rng.random() < 0.3:
        line = line.replace("é", "")
    if rng.random() < 0.2:
        line += ' {"a": [1, 2]}'
    return line


def repeated(rng):
    block = [corpus_search.code(rng) for _ in range(rng.choice([1, 3, 6]))]
    lines = []
    for _ in range(rng.choice([2, 8])):
        lines += block * rng.randint(1, 3) + [sentence(rng)] * rng.randint(0, 3)
    return "\n".join(lines) + rng.choice(["", "\n", "\n\n"])


def clocks(rng):
    formats = [
        "2024-01-02 {}:20:{} INFO {}", "app[{}:20:{}] {}", "srv 2024-01-02 {}:20:{},123 {}",
        '10.0.0.1 - - [02/Jan/2024:{}:20:{} +0000] "GET /{}"', "x.py:{}:20:{} {}", "Jan  2 {}:20:{} host {}",
        "f.log:7:2024-01-02 {}:20:{} {}",
    ]
    chosen = rng.sample(formats, rng.choice([1, 1, 2]))
    return "\n".join(
        rng.choice(chosen).format(rng.choice(["10", "9", "11"]), f"{rng.randint(0, 59):02}", word(rng))
        for _ in range(rng.choice([3, 12, 40]))
    )


def colored(rng):
    return "\n".join(
        f"\x1b[3{rng.randint(0, 7)}m{line}\x1b[0m" if rng.random() < 0.5 else line
        for line in corpus_logs.log(rng).split("\n")[:80]
    )


def search(rng):
    return "\n".join(sorted(corpus_search.search(rng).split("\n"))[: rng.choice([5, 40, 200])])


def records(rng):
    items = [{"id": i, "name": word(rng), "status": rng.choice(["ok", "error"]), "note": sentence(rng)}
             for i in range(rng.choice([2, 12, 40]))]
    return json.dumps(items, indent=rng.choice([None, 2]))


def document(rng):
    return corpus_json.document(rng)[:20000]


def cut(rng):
    text = records(rng)
    return text[: rng.randint(1, len(text))]


SIMPLE = [
    yaml, toml, ini, csv, markdown, fixed, code, html, git_status, paths, tagged, dense, repeated, clocks,
    colored, search, records, document, cut, corpus_logs.log, corpus_search.diff, corpus_search.prose,
]


def mixed(rng):
    parts = []
    for _ in range(rng.choice([2, 3, 5])):
        make = rng.choice([records, code, search, tagged, corpus_search.prose, document, dense, clocks])
        part = "\n".join(make(rng).split("\n")[: rng.choice([3, 20, 60])])
        if make is code or rng.random() < 0.15:
            part = f"```{rng.choice(['py', 'js title', '', 'json'])}\n{part}\n```"
        parts.append(part)
    return rng.choice(["\n", "\n\n", " "]).join(parts)


def text(rng):
    made = rng.choice(SIMPLE)(rng) if rng.random() < 0.75 else mixed(rng)
    if len(made) > 40000:
        made = made[:40000]
    roll = rng.random()
    if roll < 0.06:
        tag = rng.choice(["output", "stdout", "tool_result"])
        made = f"<returncode>0</returncode>\n<{tag}>\n{made}\n</{tag}>"
    elif roll < 0.1:
        made = rng.choice([" \n", "\u00a0", "\x1c"]) + made
    elif roll < 0.13:
        made = made.replace(" ", rng.choice(["\u3000", "\t", "日本"]), 5)
    elif roll < 0.15:
        made = made.replace("\n", "\r\n")
    return made


def english(rng):
    """Sentences as in answers of web tools, with things that must not get lost."""
    subject = ["The server", "This function", "A new worker", "Our deployment", "The cache", "Each request", "It", "The user"]
    verb = ["returns", "does not accept", "must never drop", "usually retries", "should log", "loads", "can't parse", "rejects"]
    what = ["the response", "an empty queue", "files in /usr/lib/python3", "42 records", "IndexError", "the --force flag",
            "3.14 seconds", "os.path values", "HTTP 503 errors", "0x7fff2038", "every item or none", "config.json", "a naïve résumé"]
    when = ["when the connection is closed", "because the documentation says so", "unless the limit was reached",
            "after a while", "in most of the common cases", "and the tests pass", "before the next deployment starts", "",
            "as described in https://example.com/docs/a/b?c=d", "(see the section about timeouts below)", "数据处理"]
    lines = []
    for _ in range(rng.choice([4, 10, 10, 25])):
        sentences = [
            " ".join(filter(None, [rng.choice(subject), rng.choice(verb), rng.choice(what), rng.choice(when)]))
            for _ in range(rng.randint(1, 5))
        ]
        lines.append(". ".join(sentences) + rng.choice([".", ".", ".\n", ":", "!"]))
        if rng.random() < 0.05:
            lines.append("".join(rng.choices("abcdefXYZ0189+/", k=rng.choice([90, 700, 4000]))))
        if rng.random() < 0.05:
            lines += [f"{word(rng)}   {i}    {word(rng)}" for i in range(rng.choice([2, 5]))]
    return "\n".join(lines)


def command(rng):
    file = rng.choice([path(rng, "py"), "package-lock.json", "a/go.sum", "'my file.txt'", "$X"])
    simple = [
        f"cat {file}", f"sed -n '1,20p' {file}", f"sed -i 's/a/b/' {file}", f"sed -ne 5p {file}", f"head -20 {file}",
        f"tail -n 5 {file} | grep x", f"nl -ba {file}", f"git show HEAD:{file}", f"git --no-pager show --no-color x:{file} --",
        f"git show HEAD {file}", f"grep -rn {word(rng)} src", f"rg -l {word(rng)}", f"rg --files | sort | head -5",
        f"rg -e -l {file}", f"rg --glob '*.py' --files", f"grep -rl {word(rng)} .", f"grep -A 3 -lr x", "git grep -n x",
        f"fd -e py", "fd -x rm", "ls -la", f"echo hi > {file}", f"cat {file} > out", f"cat {file} | tee x",
        f"cat <<EOF\n{file}\nEOF", f"bash -lc 'cat {file.strip(chr(39))}'", f"sh -c \"grep -rn x\"",
        "sh -c 'cat \"$1\"' _ package-lock.json", "sudo sh -c 'cat \"${2}\"' a b yarn.lock", f"X=1 sudo cat {file}",
        f"timeout 5 cat {file}", f"rtk cat {file}", f"cat {file} # comment > x", f"cat \\\n  {file}", f"cat 'a > b'",
        "Get-ChildItem -Recurse -Name | Sort-Object -Descending | Select-Object -First 5", "gci -r | Resolve-Path -Relative",
        "pwsh -Command \"gci -Name | select -f 3\"", "rg --files | sort -k 2 | uniq -c", "rg --files | sort x.txt",
        "rg --files | select -sk 2 -last:3", "powershell -c 'rg.exe -l x | sort'", "rg -l 'a|b' | awk 1", "rg -l a\\|b", "",
        "Resolve-Path -Relative a", "python x.py", "C:\\tools\\rg.exe --files", "grep -l x 'unclosed", "rg --files | head --lines=3",
        "rg --files | head --l 3", "rg --files | sort --re", "cat \"a\\\"b\"", "/usr/bin/cat x", "xargs -n 1 cat x",
    ]
    made = rng.choice(simple)
    if rng.random() < 0.3:
        made = f"cd {rng.choice(['src', 'a b'])} {rng.choice(['&&', ';'])} {made}"
    if rng.random() < 0.25:
        made += rng.choice([" && ", "; ", " || ", "\n", " |\n"]) + rng.choice(simple)
    return made


def passages(rng):
    """Texts that share lines, with line numbers that may be shifted."""
    source = [corpus_search.code(rng) for _ in range(40)] + ["return", "  }", "数据 'x' \"y\"", "it's\t\x07"]
    made = []
    for message in range(rng.choice([2, 5, 12])):
        lines = []
        for _ in range(rng.randint(1, 4)):
            start = rng.randrange(len(source))
            size = rng.choice([2, 3, 8, 25])
            chosen = source[start : start + size]
            style = rng.choice(["plain", "colon", "tab"])
            first = start + 1 + rng.choice([0, 0, 5, 100])
            if style != "plain":
                separator = ":" if style == "colon" else "\t"
                chosen = [f"{first + i}{separator}{line}" for i, line in enumerate(chosen)]
            lines += chosen
        made.append({"text": "\n".join(lines), "message": message * 2, "fixed": rng.random() < 0.2})
    return made
