"""Verify the release snapshots together or validate one checkout in isolation."""

import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
FILES = ("web-v1.json", "web-example.json")


def load(directory: Path):
    return [json.loads((directory / file).read_text("utf8")) for file in FILES]


def verify(spec, example):
    if spec["servers"] != [{"url": "/api/web/v1"}]:
        raise ValueError("Unexpected web prefix")
    schemas = spec["components"]["schemas"]
    for name, value in (
        ("Chat", example["request"]),
        ("Answer", example["answer"]),
        ("Source", example["answer"]["sources"][0]),
    ):
        required = set(schemas[name]["required"])
        if required - value.keys() or value.keys() - schemas[name]["properties"].keys():
            raise ValueError(f"{name} example does not match contract")
    paths = spec["paths"]
    content = paths["/chat/stream"]["post"]["responses"]["200"]["content"]
    events = content["text/event-stream"]["x-events"]
    sync = paths["/chat"]["post"]["responses"]["200"]["content"]["application/json"]
    if set(events) != {"status", "token", "error", "done"} or events["done"] != sync["schema"]:
        raise ValueError("SSE must terminate with the synchronous answer schema")


if __name__ == "__main__":
    snapshot = load(HERE)
    verify(*snapshot)
    for peer in sys.argv[1:]:
        other = load(Path(peer) / "contracts")
        if snapshot != other:
            raise SystemExit(f"Web contract drift: {peer}")
    print(f"Web {snapshot[0]['info']['version']} OK ({len(sys.argv)} snapshots)")
