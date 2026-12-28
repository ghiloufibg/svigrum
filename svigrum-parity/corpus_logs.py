"""Synthetic build and test logs."""

WORDS = (
    "user order cache index parser token session queue worker config module service handler "
    "client request payload schema commit branch render météo 数据 naïve ünit"
).split()
TYPES = "ValueError KeyError TimeoutError app.CustomException DeprecationWarning OSError".split()


def word(rng):
    return rng.choice(WORDS)


def path(rng, extension):
    return f"src/{word(rng)}/{word(rng)}_{rng.randint(1, 40)}.{extension}"


def sentence(rng):
    return " ".join(word(rng) for _ in range(rng.randint(2, 8)))


def plain(rng):
    level = rng.choice(["INFO", "INFO", "INFO", "DEBUG", "TRACE", "WARN", "ERROR", "info", "Fatal"])
    stamp = f"2025-01-{rng.randint(10, 28)} 10:{rng.randint(10, 59)}:{rng.randint(10, 59)}"
    return [
        f"{stamp} {level} {sentence(rng)} id={rng.randint(1, 9999)} at 0x{rng.getrandbits(32):x}"
    ]


def noise(rng):
    return [
        rng.choice(
            [
                "",
                "   ",
                "\t",
                sentence(rng),
                f"warning: unused variable `{word(rng)}` in /usr/{word(rng)}/{word(rng)}/x",
                f"WARNING: {word(rng)} took {rng.randint(1, 900)}ms = {rng.random():.3f}",
                f"warnings_filter {word(rng)} no_error errors error_count failed",
                f"error: {sentence(rng)}",
                f"Error {rng.randint(1, 5)}: critical {word(rng)}",
                "-" * rng.randint(3, 40),
                f"error[E0{rng.randint(100, 999)}]: mismatched types",
                f"  --> {path(rng, 'rs')}:{rng.randint(1, 99)}:{rng.randint(1, 99)}",
                f"{rng.randint(1, 99)} passed, {rng.randint(0, 9)} failed in {rng.random():.2f}s",
                f"Tests:  {rng.randint(1, 99)} total",
                "Tests: none",
                f"Total time: {rng.randint(1, 99)}s",
                "Build succeeded",
                "Build started",
                "Compile step failed",
                f"\u00a0{sentence(rng)}\u3000",
                f"{sentence(rng)}\r",
            ]
        )
    ]


def tool(rng):
    return [
        rng.choice(
            [
                f"npm ERR! code E{rng.randint(400, 500)}",
                f"npm WARN deprecated {word(rng)}@{rng.randint(1, 9)}.0.0",
                f"   Compiling {word(rng)} v0.{rng.randint(1, 99)}.0",
                f"    Finished test [unoptimized] in {rng.random():.2f}s",
                f"PASS {path(rng, 'test.js')}",
                f"FAIL {path(rng, 'test.js')}",
                f"make[{rng.randint(1, 4)}]: Entering directory '/{word(rng)}'",
                f"gcc -c {path(rng, 'c')}",
                f"{path(rng, 'py')}::test_{word(rng)} PASSED [{rng.randint(1, 99):3}%]",
                f"{path(rng, 'py')}::test_{word(rng)} FAILED [{rng.randint(1, 99):3}%]",
                f"collected {rng.randint(1, 300)} items",
            ]
        )
    ]


def python_trace(rng):
    lines = ["Traceback (most recent call last):"]
    for _ in range(rng.randint(1, 30)):
        folder = rng.choice(["", "/usr/lib/python3.12/", "/venv/lib/python3.12/site-packages/"])
        lines.append(f'  File "{folder}{path(rng, "py")}", line {rng.randint(1, 500)}, in {word(rng)}')
        lines.append(f"    {word(rng)}({word(rng)})")
    lines.append(f"{rng.choice(TYPES)}: {sentence(rng)}")
    if rng.random() < 0.3:
        lines += ["", "During handling of the above exception, another exception occurred:", ""]
        lines += python_trace(rng)
    return lines


def java_trace(rng):
    lines = [f"java.lang.IllegalStateException: {sentence(rng)}"]
    for _ in range(rng.randint(1, 35)):
        owner = rng.choice(["com.acme.app", "java.base/java.util", "java.util", "jdk.internal", "sun.x"])
        source = rng.choice(["Service.java:12", "Native Method", "Unknown Source"])
        lines.append(f"\tat {owner}.{word(rng)}.Run$1.call({source})")
    if rng.random() < 0.5:
        lines.append(f"Caused by: java.io.IOException: {sentence(rng)}")
        lines += [f"\tat com.acme.{word(rng)}.X.y(X.java:{i})" for i in range(rng.randint(1, 5))]
        lines.append(f"\t... {rng.randint(1, 30)} more")
    return lines


def js_trace(rng):
    lines = [f"TypeError: {sentence(rng)}"]
    for _ in range(rng.randint(1, 30)):
        place = rng.choice(["/app/src/", "/app/node_modules/x/", "node:internal/"])
        lines.append(f"    at {word(rng)}.{word(rng)} ({place}{path(rng, 'js')}:{rng.randint(1, 99)}:7)")
    return lines


def rust_trace(rng):
    lines = [f"thread 'main' panicked at {path(rng, 'rs')}:4:5:", sentence(rng), "stack backtrace:"]
    for i in range(rng.randint(1, 28)):
        symbol = rng.choice(["std::panicking::begin", "core::ops::call", f"app::{word(rng)}::run"])
        lines.append(f"  {i:2}:     0x{rng.getrandbits(44):x} - {symbol}")
        if rng.random() < 0.5:
            lines.append(f"             at ./{path(rng, 'rs')}:{rng.randint(1, 99)}:9")
    lines.append("note: run with `RUST_BACKTRACE=full` for a verbose backtrace.")
    return lines


def go_trace(rng):
    lines = [f"panic: {sentence(rng)}", "", f"goroutine {rng.randint(1, 40)} [running]:"]
    for _ in range(rng.randint(1, 24)):
        lines.append(f"{rng.choice(['main', 'runtime', 'github.com/acme/app'])}.{word(rng)}(0x1, 0x2)")
        lines.append(f"\t{rng.choice(['/usr/local/go/src/', '/app/'])}{path(rng, 'go')[:-3]}.go:{rng.randint(1, 99)} +0x1d")
    lines.append("created by main.start in goroutine 1")
    return lines


def dotnet_trace(rng):
    lines = [f"Unhandled exception. System.InvalidOperationException: {sentence(rng)}"]
    for _ in range(rng.randint(1, 28)):
        owner = rng.choice(["System.Linq", "Microsoft.Hosting", "Acme.App"])
        lines.append(f"   at {owner}.{word(rng)}(String s) in /src/{path(rng, 'cs')}:line {rng.randint(1, 99)}")
    if rng.random() < 0.4:
        lines += ["   --- End of inner exception stack trace ---", "Acme.App.FooException: x"]
    return lines


def pytest_summary(rng):
    count = rng.randint(1, 40)
    lines = [f"E   {rng.choice(TYPES)}: {sentence(rng)}"] if rng.random() < 0.6 else []
    lines.append("=========== short test summary info ===========")
    for _ in range(count):
        reason = f" - {rng.choice(TYPES)}: {sentence(rng)}" if rng.random() < 0.7 else ""
        lines.append(f"{rng.choice(['FAILED', 'ERROR'])} {path(rng, 'py')}::test_{word(rng)}{reason}")
    lines.append(f"========= {count} failed, {rng.randint(1, 99)} passed in 3.21s =========")
    return lines


TRACES = [python_trace, java_trace, js_trace, rust_trace, go_trace, dotnet_trace, pytest_summary]


def log(rng):
    """A log in which one kind of line dominates, as in real ones."""
    main = rng.choice([plain, noise, tool, plain])
    others = [plain, noise, tool, *TRACES]
    size = rng.choice([rng.randint(1, 60), rng.randint(50, 200), rng.randint(200, 600)])
    share = rng.choice([0.02, 0.1, 0.4])
    lines = []
    while len(lines) < size:
        source = rng.choice(others) if rng.random() < share else main
        block = source(rng)
        lines += block * (rng.randint(2, 60) if rng.random() < 0.03 else 1)
    return "\n".join(lines)
