#!/usr/bin/env python3
"""Deterministic, non-LLM HTML sanitizer for River Stage 1 (untrusted intake).

Usage: python3 -I sanitize-html.py <input.html> <output.html>

The input is hostile scraper HTML. The output is a static JVM test fixture.
The sanitizer keeps the DOM shape and attributes that site parsers select on.
It removes the content that can carry active code or hidden instructions:

- <script>, <style>, <noscript>, <iframe>, <object>, <embed>, <template>,
  <svg>, <math>, <link> elements, and their contents.
- HTML comments and processing instructions.
- on* event-handler attributes and srcdoc attributes.
- Zero-width, bidi-override, and Unicode tag characters.

Entities in text nodes stay encoded as they were in the source, so
entity-decoding bugs still reproduce. Attribute values are decoded and
re-escaped: the value is the same, but the entity form can change. The script prints a JSON report to stdout. The report
includes heuristic prompt-injection markers for Owner review. These markers
are a warning only: sanitizing does not make the text trusted.
"""

import html
import html.entities
import json
import re
import sys
from html.parser import HTMLParser

MAX_INPUT_BYTES = 5 * 1024 * 1024

# Elements removed together with their whole subtree.
DROP_SUBTREE = {
    "script", "style", "noscript", "iframe", "object", "template", "svg", "math",
}
# Void elements removed (they have no subtree).
DROP_VOID = {"link", "embed"}
VOID = {
    "area", "base", "br", "col", "embed", "hr", "img", "input", "link",
    "meta", "param", "source", "track", "wbr",
}
DROP_ATTR = re.compile(r"^(on.*|srcdoc)$", re.IGNORECASE)
# Zero-width, bidi embedding/override/isolate, BOM, and the Unicode tag block.
HIDDEN_CHARS = re.compile(
    "[\u200b-\u200f\u202a-\u202e\u2060-\u2064\u2066-\u2069\ufeff\U000e0000-\U000e007f]"
)
INJECTION_MARKERS = re.compile(
    r"ignore (all |any )?(previous|prior|above) instructions"
    r"|disregard (the |all )?(previous|prior|above)"
    r"|system prompt|you are (an? )?(ai|assistant|language model|llm)"
    r"|<\s*/?\s*(system|assistant|user)\s*>"
    r"|\b(gh[pousr]_[A-Za-z0-9]{20,}|AKIA[0-9A-Z]{16})\b"
    r"|curl\s+[^\s]+\s*\|\s*(ba)?sh|git push|ssh-rsa",
    re.IGNORECASE,
)


class Sanitizer(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=False)
        self.out = []
        self.drop_stack = []  # names of open DROP_SUBTREE elements
        self.removed = {}
        self.hidden_chars = 0
        self.dropped_attrs = 0

    def _count(self, key):
        self.removed[key] = self.removed.get(key, 0) + 1

    def _clean(self, text):
        cleaned, n = HIDDEN_CHARS.subn("", text)
        self.hidden_chars += n
        return cleaned

    def _attrs(self, attrs):
        parts = []
        for name, value in attrs:
            if DROP_ATTR.match(name):
                self.dropped_attrs += 1
                continue
            if value is None:
                parts.append(f" {name}")
            else:
                parts.append(f' {name}="{html.escape(self._clean(value), quote=True)}"')
        return "".join(parts)

    def handle_starttag(self, tag, attrs):
        if self.drop_stack:
            if tag in DROP_SUBTREE:
                self.drop_stack.append(tag)
            return
        if tag in DROP_SUBTREE:
            self._count(tag)
            self.drop_stack.append(tag)
            return
        if tag in DROP_VOID:
            self._count(tag)
            return
        self.out.append(f"<{tag}{self._attrs(attrs)}>")

    def handle_startendtag(self, tag, attrs):
        if self.drop_stack:
            return
        if tag in DROP_SUBTREE or tag in DROP_VOID:
            self._count(tag)
            return
        self.out.append(f"<{tag}{self._attrs(attrs)} />")

    def handle_endtag(self, tag):
        if self.drop_stack:
            if tag == self.drop_stack[-1]:
                self.drop_stack.pop()
            return
        if tag in VOID:  # includes the dropped void elements
            return
        self.out.append(f"</{tag}>")

    def handle_data(self, data):
        if not self.drop_stack:
            self.out.append(self._clean(data))

    def handle_entityref(self, name):
        if self.drop_stack:
            return
        # HTMLParser also reports a bare "&name" (as in "Q&A") here. Keep the
        # entity form only for a real entity; otherwise keep a literal "&".
        if name + ";" in html.entities.html5:
            self.out.append(f"&{name};")
        else:
            self.out.append(f"&amp;{name}")

    def handle_charref(self, name):
        if not self.drop_stack:
            self.out.append(f"&#{name};")

    def handle_comment(self, data):
        self._count("comment")

    def handle_decl(self, decl):
        if decl.lower().startswith("doctype"):
            self.out.append(f"<!{decl}>")

    def handle_pi(self, data):
        self._count("processing_instruction")

    def unknown_decl(self, data):
        self._count("unknown_decl")


def main(argv):
    if len(argv) != 3:
        print("usage: sanitize-html.py <input.html> <output.html>", file=sys.stderr)
        return 2
    with open(argv[1], "rb") as fh:
        raw = fh.read(MAX_INPUT_BYTES + 1)
    if len(raw) > MAX_INPUT_BYTES:
        print(f"input exceeds {MAX_INPUT_BYTES} bytes", file=sys.stderr)
        return 1
    text = raw.decode("utf-8", errors="replace")

    parser = Sanitizer()
    parser.feed(text)
    parser.close()
    result = "".join(parser.out)
    if not result.endswith("\n"):
        result += "\n"
    with open(argv[2], "w", encoding="utf-8") as fh:
        fh.write(result)

    markers = sorted({m.group(0).lower() for m in INJECTION_MARKERS.finditer(result)})
    report = {
        "input_bytes": len(raw),
        "output_bytes": len(result.encode("utf-8")),
        "removed": parser.removed,
        "dropped_attributes": parser.dropped_attrs,
        "hidden_chars_removed": parser.hidden_chars,
        "unclosed_dropped_elements": parser.drop_stack,
        "injection_markers": markers,
    }
    print(json.dumps(report, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
