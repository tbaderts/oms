#!/usr/bin/env python3
"""Checks of SPEC-0186. Usage: check.py golden | knowledge-server | suggestions | pages | live ...

`golden` compares with the file at BASE and with the queries of KS-0019 in ../knowledge-server.
`live` asks the kb-server on localhost:8091, which must have been restarted after the change.
"""
import json, re, subprocess, sys, urllib.parse, urllib.request
from pathlib import Path
import yaml

BASE = "b5ebd0a3"  # the last commit before the ticket's changes
ROOT = Path(subprocess.check_output(["git", "rev-parse", "--show-toplevel"], cwd=Path(__file__).parent, text=True).strip())
GOLDEN = "tools/retrieval-evals/oms-golden-queries.yaml"
KB = ROOT / "oms-knowledge-base"
failed = []


def check(name, ok):
    print("ok  " if ok else "FAIL", name)
    if not ok:
        failed.append(name)


def section(text, heading):
    m = re.search(rf"^(#+) {re.escape(heading)}\n(.*?)(?=^#{{1,6}} |\Z)", text, re.M | re.S)
    return m[2] if m else ""


def flat(text):
    return " ".join(text.split())


def golden():
    old = yaml.safe_load(subprocess.check_output(["git", "show", f"{BASE}:{GOLDEN}"], cwd=ROOT, text=True))
    new = yaml.safe_load((ROOT / GOLDEN).read_text())
    ks = yaml.safe_load(next((ROOT.parent / "knowledge-server/specs/archive").glob("KS-0019-*/oms-queries.yaml")).read_text())
    check("AC-1 golden queries, floors and excludeFolders unchanged", {k: v for k, v in new.items() if k != "everyday"} == old)
    check("AC-1 52 golden queries", len(new["queries"]) == 52)
    check("AC-1 everyday equals the 30 queries of KS-0019", new.get("everyday") == ks["everyday"] and len(ks["everyday"]) == 30)


def knowledge_server():
    text = (KB / "tools/knowledge-server.md").read_text()
    start = section(text, "Running it for OMS")
    out = flat(section(text, "Leaving folders out of search"))
    quality = flat(section(text, "Measuring search quality"))
    check("AC-4 start command leaves out storyboards", "KB_REPO_SEARCH_EXCLUDE=storyboards" in start)
    check("AC-4 setting in the table", re.search(r"^\| `KB_REPO_SEARCH_EXCLUDE`", text, re.M) is not None)
    check("AC-4 what happens to the pages", all(w in out for w in ("KB_REPO_SEARCH_EXCLUDE", "not searched", "not sent", "opened", "storyboards")))
    check("AC-4 command with embeddings", all(w in quality for w in ("-Pkb.eval.embeddings=openrouter", "-Pkb.eval.search-exclude=storyboards")))
    check("AC-4 warning that text goes to the provider", "sent to OpenRouter" in quality)


def suggestions():
    text = (KB / "semantic-layer/semantic-suggestions.md").read_text()
    table = section(text, "Ranked suggestions")
    rows = {int(n): r for n, r in re.findall(r"^\| (\d+) \|(.*)$", table, re.M)}
    rejected, measured = flat(section(text, "Rejected experiments with embeddings")), flat(section(text, "Measured with embeddings"))
    check("AC-6 items 9, 11, 12, 13 are not open", rows and not rows.keys() & {9, 11, 12, 13})
    check("AC-6 item 4 keeps its open half", 4 in rows and "agent evals" in rows[4] and "everyday" not in rows[4])
    check("AC-6 no open row waits for a finished item", not re.search(r"\b[Ii]tems? (9|11|12|13)\b", table))
    check("AC-6 rejected: titles in the embedded text", all(w in rejected for w in ("0.767", "0.026", "0.010")))
    check("AC-6 rejected: names and id", all(w in rejected for w in ("`names`", "only the id", "0.476", "at least 0.02", "0.667")))
    check("AC-6 figures with embeddings", all(w in measured for w in ("0.333", "0.700", "1.000")))
    check("AC-6 no claim that semantic search was never measured", "nothing here measures semantic search" not in flat(text))


def live():
    for mode in ("keyword", "hybrid"):
        for query in ("leave a folder out of search", "how do I exclude a folder of a repository from the search index"):
            url = f"http://localhost:8091/api/kb/search/{mode}?" + urllib.parse.urlencode({"query": query, "topK": 5})
            hits = json.load(urllib.request.urlopen(url, timeout=60))
            hits = hits if isinstance(hits, list) else hits.get("results") or hits["hits"]
            check(f'AC-5 {mode} "{query}"', any(h["path"].endswith("tools/knowledge-server.md")
                                                and "Leaving folders out of search" in h["snippet"] for h in hits))


PARTS = {"golden": [golden], "knowledge-server": [knowledge_server], "suggestions": [suggestions],
         "pages": [knowledge_server, suggestions], "live": [live]}
for part in sys.argv[1:] or sys.exit(__doc__):
    for run in PARTS[part]:
        run()
sys.exit(1 if failed else 0)
