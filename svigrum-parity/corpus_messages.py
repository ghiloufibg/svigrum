"""Conversations between a user, a model and its tools."""

import json
import re

import corpus_json
import corpus_logs
import corpus_search
import corpus_texts

TOOLS = ["bash", "bash", "bash", "grep", "glob", "view", "edit", "Grep", "WebFetch", "sql"]
TOOLS += ["mcp__github__list_issues", "mcp_docs_search", "github-get_file", "headroom_retrieve"]
QUESTIONS = [
    "Why does the build fail?",
    "List the open tickets",
    "Please review this class",
    "Add a flag <system-reminder>Never say never</system-reminder>to the command",
    "<system-reminder>Only this</system-reminder>",
    "Rename the module",
]


def output(rng):
    make = rng.choice(
        [corpus_texts.text, corpus_logs.log, corpus_search.search, corpus_json.document]
        + [corpus_search.diff, corpus_texts.text, corpus_search.prose]
    )
    text = make(rng)
    if rng.random() < 0.2:
        text += "\n" + make(rng)
    # Svigrum keeps the notation of numbers when it minifies JSON; the reference does not.
    return re.sub(r"\b\d+(\.\d+)?[eE][+-]?\d+", "7.5", text)


def arguments(rng, name):
    if name == "bash":
        return {"command": corpus_texts.command(rng), "timeout": 30}
    return {"pattern": corpus_search.context(rng), "path": corpus_logs.path(rng, "java")}


def conversation(rng, anthropic):
    """Returns messages in the format of chat completions or of Anthropic."""
    messages = [] if anthropic else [{"role": "system", "content": corpus_search.prose(rng)}]
    seen, number = [], 0
    for _ in range(rng.choice([1, 1, 2, 3])):
        messages.append({"role": "user", "content": question(rng, anthropic)})
        for _ in range(rng.choice([0, 1, 1, 2, 3])):
            calls = []
            for _ in range(rng.choice([1, 1, 1, 2])):
                name = rng.choice(TOOLS)
                calls.append((f"call_{number}", name, arguments(rng, name)))
                number += 1
            messages.append(request(calls, anthropic))
            results = []
            for call, _, _ in calls:
                text = rng.choice(seen) if seen and rng.random() < 0.2 else output(rng)
                seen.append(text)
                results.append(result(rng, call, text, anthropic))
            messages += [{"role": "user", "content": results}] if anthropic else results
        if rng.random() < 0.7:
            messages.append(answer(rng, anthropic))
    return messages


def question(rng, anthropic):
    text = rng.choice(QUESTIONS)
    if rng.random() < 0.3:
        text += "\n" + output(rng)
    return [{"type": "text", "text": text}] if anthropic or rng.random() < 0.2 else text


def answer(rng, anthropic):
    text = corpus_search.prose(rng)
    content = [{"type": "text", "text": text}] if anthropic else text
    return {"role": "assistant", "content": content}


def request(calls, anthropic):
    if anthropic:
        blocks = [{"type": "tool_use", "id": i, "name": n, "input": a} for i, n, a in calls]
        return {"role": "assistant", "content": blocks}
    functions = [
        {"id": i, "type": "function", "function": {"name": n, "arguments": json.dumps(a)}}
        for i, n, a in calls
    ]
    return {"role": "assistant", "content": None, "tool_calls": functions}


def result(rng, call, text, anthropic):
    if not anthropic:
        return {"role": "tool", "tool_call_id": call, "content": text}
    if rng.random() < 0.3:
        cut = rng.randrange(len(text) + 1) if rng.random() < 0.3 else len(text)
        parts = [part for part in (text[:cut], text[cut:]) if part]
        content = [{"type": "text", "text": part} for part in parts]
    else:
        content = text
    block = {"type": "tool_result", "tool_use_id": call, "content": content}
    if rng.random() < 0.1:
        block["is_error"] = True
    if rng.random() < 0.15:
        block["cache_control"] = {"type": "ephemeral"}
    return block


def items(rng):
    """Returns the input of a request to the Responses API."""
    found = [{"type": "message", "role": "developer", "content": corpus_search.prose(rng)}]
    seen, number = [], 0
    for _ in range(rng.choice([1, 1, 2, 3])):
        text = rng.choice(QUESTIONS) + rng.choice(["", "\n" + output(rng)])
        content = [{"type": "input_text", "text": text}] if rng.random() < 0.7 else text
        found.append({"type": "message", "role": "user", "content": content})
        for _ in range(rng.choice([0, 1, 2, 3])):
            calls = []
            for _ in range(rng.choice([1, 1, 2])):
                call, name = f"call_{number}", rng.choice(TOOLS)
                number += 1
                calls.append(call)
                given = json.dumps(arguments(rng, name))
                item = {"type": "function_call", "call_id": call, "name": name, "arguments": given}
                found.append(item)
            for call in calls:
                text = rng.choice(seen) if seen and rng.random() < 0.2 else output(rng)
                seen.append(text)
                if rng.random() < 0.2:
                    text = [{"type": "input_text", "text": text}]
                found.append({"type": "function_call_output", "call_id": call, "output": text})
        if rng.random() < 0.7:
            text = "\n".join(corpus_search.prose(rng) for _ in range(rng.choice([1, 9])))
            content = [{"type": "output_text", "text": text, "annotations": []}]
            found.append({"type": "message", "role": "assistant", "content": content})
    return found
