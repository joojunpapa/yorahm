#!/usr/bin/env python3
"""Make an anonymised shape sample of a Claude Code transcript for the parser tests (D62 ①).

Usage: python3 -I tools/transcript-shapes.py <transcript.jsonl> > core/src/test/resources/transcript/shapes-<version>.jsonl

Keeps up to 3 records of every shape (type · subtype · block types · attachment type · user tag) that the app's helper
lets through, and replaces every text with "x" — only structure, tool names, tags and ids survive. A key that does not
read like a field name (a path, a sentence) becomes k1, k2, …. Read the output before committing it anyway.

The app's Copy shape (core TranscriptShape, D157 B) follows the same rules line by line — TranscriptShapeTest runs both —
so a shape a person pasted into an issue can go into a sample as it is.
"""

import json
import re
import sys

PASS = {"user", "assistant", "system", "attachment", "ai-title"}
KEEP_KEYS = {"type", "subtype", "role", "name", "stop_reason", "level", "id", "tool_use_id", "uuid", "parentUuid",
             "isMeta", "isSidechain", "isCompactSummary", "is_error", "version", "timestamp", "trigger"}
TAG = re.compile(r"^\s*<([a-z-]+)")
PLAIN_KEY = re.compile(r"[A-Za-z_][A-Za-z0-9_-]{0,39}")  # fullmatch


def blank(v, key=None):
    if isinstance(v, str):
        return v if key in KEEP_KEYS else "x"
    if isinstance(v, list):
        return [blank(x) for x in v]
    if isinstance(v, dict):
        out, hidden = {}, 0
        for k, x in v.items():
            plain = PLAIN_KEY.fullmatch(k)
            hidden += 0 if plain else 1
            out[k if plain else "k%d" % hidden] = blank(x, k)
        return out
    return v


def user_string(s):
    tag = (TAG.match(s) or [None, None])[1]
    if tag == "channel":
        return '<channel source="plugin:telegram:telegram" chat_id="1" message_id="1" user="1" ts="x">x</channel>'
    if tag == "task-notification":
        return "<task-notification>\n<task-id>x</task-id>\n<status>completed</status>\n<summary>x</summary>\n</task-notification>"
    if tag == "command-name":
        name = re.search(r"<command-name>(.*?)</command-name>", s)
        return "<command-name>%s</command-name>\n<command-message>x</command-message>\n<command-args></command-args>" % (name.group(1) if name else "/x")
    if tag:
        return "<%s>x</%s>" % (tag, tag)
    return "x"


def shape(d):
    msg = d.get("message") or {}
    att = d.get("attachment") or {}
    c = att.get("prompt") if d.get("type") == "attachment" else msg.get("content")
    blocks = tuple(b.get("type") if isinstance(b, dict) else "?" for b in c) if isinstance(c, list) else ("str",)
    tag = (TAG.match(c) or [None, None])[1] if isinstance(c, str) else None
    return d.get("type"), d.get("subtype"), blocks, att.get("type"), tag, bool(d.get("isMeta"))


def one(d):
    """The shape of one record (also what TranscriptShapeTest compares with the app's)."""
    out = blank(d)
    msg = d.get("message") or {}
    if isinstance(msg.get("content"), str):
        out["message"]["content"] = user_string(msg["content"])
    prompt = (d.get("attachment") or {}).get("prompt")
    if d.get("type") == "attachment" and isinstance(prompt, str):  # blocks when it carries pictures (2026-12-04)
        out["attachment"]["prompt"] = user_string(prompt)
    for b in (out.get("message") or {}).get("content") or []:
        if isinstance(b, dict) and b.get("type") == "tool_use":
            b["input"] = {"command": "x"}
    return json.dumps(out, ensure_ascii=False, separators=(",", ":"))


def main(path):
    seen = {}
    for line in open(path, encoding="utf-8"):
        d = json.loads(line)
        if d.get("type") not in PASS or (d.get("type") == "attachment" and d["attachment"].get("type") != "queued_command"):
            continue
        k = shape(d)
        if seen.get(k, 0) >= 3:
            continue
        seen[k] = seen.get(k, 0) + 1
        print(one(d))


if __name__ == "__main__":
    main(sys.argv[1])
