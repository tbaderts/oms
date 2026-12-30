---
aliases: [architecture/mcp-server]
type: Component
title: "Knowledge Server (MCP)"
description: "kb-server, from the knowledge-server repository: a MCP server that serves this knowledge base to AI assistants with overview, search, read and related-page tools; how to start it for the OMS and what its settings do."
tags: [component, mcp, spring-ai, knowledge-base, search, relations]
status: stable
updated: "2026-12-30T10:50:00Z"
component: "kb-server"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/KbServerApplication.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/kb/KnowledgeBaseTools.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/kb/RelatedKnowledgeTool.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/docs/ConceptRelations.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/docker-compose.yml"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/index/OpenRouterEmbeddingModel.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/resources/application.yml"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/index/KnowledgeIndexService.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/docs/DocumentRepository.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/docs/RepositoryProperties.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/kb/KnowledgeBaseToolsTest.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/index/RetrievalEvalTest.java"
  - resource: "repo:.mcp.json"
  - resource: "repo:.github/workflows/openwiki-wiki-publish.yml"
  - resource: "repo:tools/docs-check/wiki-publish.mjs"
  - resource: "repo:tools/agent-evals/oms-kb-agent-evals.yaml"
  - resource: "repo:tools/retrieval-evals/oms-golden-queries.yaml"
---
# Knowledge Server (MCP)

`kb-server` (port 8091) is how AI assistants read this knowledge base: Claude Code, Copilot and the developer
cockpit's [KB Chat](developer-cockpit.md#kb-chat). People use its web UI, the [KB Explorer](kb-explorer.md).

Both live in their own repository, [knowledge-server](https://github.com/tbaderts/knowledge-server). The server is
general-purpose: nothing in it knows about orders, and `oms-knowledge-base` is one of the repositories it is
configured with. It serves no live orders; use the [Query API](../domain/interfaces/query-api.md) for those.

Capability: [Knowledge Services](../capabilities/knowledge-services.md).

## Running it for OMS

Clone the repository next to this checkout, then start it with this knowledge base as its repository:

```bash
git clone https://github.com/tbaderts/knowledge-server ../knowledge-server   # once
cd ../knowledge-server
KB_REPO_NAME=oms-knowledge-base KB_REPO_PATH=../oms/oms-knowledge-base \
KB_REPO_SEARCH_EXCLUDE=storyboards \
KB_REPO2_NAME=openwiki KB_REPO2_PATH=../oms/openwiki \
KB_RELATION_KEYS=capability,actors docker compose up -d --build
```

The same variables can stand in the `.env` of that repository instead. `KB_RELATION_KEYS` adds the relations that requirements and
use cases state in `capability` and `actors`. `KB_REPO_SEARCH_EXCLUDE` keeps the storyboards
[out of search](#leaving-folders-out-of-search).

- **Endpoints.** MCP is at `http://localhost:8091/mcp` and the UI at `http://localhost:8097`.
- **Registration.** `.mcp.json` and `.vscode/mcp.json` register the server as `knowledge`.
- **Document paths** start with the repository name, for example `oms-knowledge-base/domain/model/order.md`.
- **Two repositories.** Search covers this knowledge base and [openwiki](#openwiki-the-second-repository), and labels
  every hit with its repository.
- **After a change, restart the server.** It builds the search index at startup, and the links and relations
  on their first use after it, and keeps both until the next start. Page reads, former paths and the overview use the files as they are now.

The server can also run without Docker or over stdio; see its README.

## Optional settings

These variables of the server's Docker Compose file go into its `.env` or in front of the start command. The start command
above sets only `KB_RELATION_KEYS` and `KB_REPO_SEARCH_EXCLUDE`.

| Variable | Default | Effect |
|---|---|---|
| `KB_RELATION_KEYS` | empty | Front matter keys to read as typed relations, comma-separated; the key becomes the relation name. Without it the server has only the relations of the `relations` blocks ([Knowledge Graph](../semantic-layer/knowledge-graph.md#relations-that-the-knowledge-server-follows)) |
| `KB_REPO_SEARCH_EXCLUDE`, `KB_REPO2_SEARCH_EXCLUDE` | empty | Folders of the first and second repository that search leaves out, comma-separated ([below](#leaving-folders-out-of-search)) |
| `EMBEDDINGS_ENABLED` | `true` | Semantic search. With `false`, or when the provider does not answer, search is keyword only |
| `EMBEDDINGS_PROVIDER` | `ollama` | Who computes the embeddings: `ollama` or `openrouter` ([below](#embeddings-ollama-or-openrouter)) |
| `EMBEDDINGS_MODEL` | empty | Another model of that provider, with at most 1,024 dimensions. Empty means `mxbai-embed-large` (Ollama) or `baai/bge-m3` (OpenRouter) |
| `OLLAMA_BASE_URL` | Ollama on the Docker host | Where Ollama runs |
| `OPENROUTER_API_KEY` | empty | Needed for `EMBEDDINGS_PROVIDER=openrouter`. It belongs only in the server's `.env`, which git ignores |
| `OPENROUTER_DATA_COLLECTION` | `deny` | `deny` uses only hosts that do not collect data; `allow` uses any |
| `CHAT_ENABLED`, `CHAT_PROVIDER`, `CHAT_MODEL` | `false`, `ollama`, empty | The chat of the KB Explorer. `ollama` needs a chat model with tool calling |
| `ANTHROPIC_API_KEY` | empty | Needed for `CHAT_PROVIDER=anthropic`. Questions and the excerpts that the tools return are then sent to Anthropic |

### Leaving folders out of search

`KB_REPO_SEARCH_EXCLUDE` names folders of the repository whose pages are not searched, in any mode. They are also not sent to
the provider of the embeddings. They stay in the overview and can still be opened and linked.

- **Value.** Folders relative to the repository's directory, comma-separated, for example `storyboards,archive/old`. Subfolders
  are included; a folder whose name only starts the same is not.
- **Mistakes.** An absolute path or one with `..` stops the start. A folder that does not exist gives a warning in the log.
- **For the OMS, exclude `storyboards`.** It is [not part of the bundle](../okf-conventions.md) and its steps push better pages
  down: keyword search finds an answer to 33 % of the [everyday queries](#measuring-search-quality) without the folder and to
  27 % with it.

### Embeddings: Ollama or OpenRouter

- **Ollama** (default) runs locally and needs `ollama pull mxbai-embed-large`.
- **OpenRouter** is for a computer without Ollama. Set `EMBEDDINGS_PROVIDER=openrouter` and `OPENROUTER_API_KEY`.
  **The text of every indexed page and every search query are then sent to OpenRouter** and to the host of the model. Use it
  only when every repository that the server serves may leave the computer.
- **When it does not work,** search is keyword only and the server's log says why. A missing key is one reason; another is that no host
  of the model accepts `deny`.

A new model embeds all pages again at the next start. The model's other settings are in the server's
[README](https://github.com/tbaderts/knowledge-server/blob/main/kb-server/README.md#configuration).

## MCP tools for search and reading

| Tool | What it does |
|---|---|
| `getKnowledgeBaseOverview` | The repositories, their categories, and one line per page with title, path, type, status, trust tier and a mark for stale pages. Filters: `repository`, `category`, `type`. `detailed=true` adds tags, version, description and top-level sections. Call it once per session |
| `searchKnowledgeBase` | Search over sections: keywords (BM25) plus meaning (embeddings), fused by rank |
| `readKnowledgeBase` | A whole page (metadata, text, links, "cited by", relations, outline) or one section by anchor. A former path works too: the answer starts with `> Moved: <old> is now <new>`, from the page's `aliases` |
| `getRelatedKnowledge` | The pages related to one page through typed relations, in both directions, for example [from a capability to its specification](../semantic-layer/knowledge-graph.md#from-a-capability-to-the-decision-behind-it). The page is named by path, `id` (`FR-010`) or one of its `names`. Filters: `relation`, `direction`, `type`; `depth` 1 to 3 |
| `ping` | Health check |

## Search filters and results

`searchKnowledgeBase` returns 5 hits by default and at most 20 (`topK`).

- **Filters**, all exact: `repository`, `type`, `tag`, `status` and `category` (the top-level folder, for example
  `architecture`). All but `repository` ignore case.
- **`relatedTo`** limits the search to one page and the pages related to it, in both directions; `relatedDepth` (1 to 3)
  widens it.
- **Deprecated pages** are left out unless `status=deprecated` is asked for.
- **Each hit** gives its citation `path#anchor`, heading path, lines, type, status and trust tier, its fused score, its rank in each
  search and an excerpt. Without embeddings there is no semantic rank. The answer says "BM25 keyword only" only when the
  index was built without any; if the model fails later, it still says "hybrid", and the hits just have no semantic rank.

The REST API `/api/kb` serves the same index to the KB Explorer: repositories, documents, sections, links, relations,
search and chat.

## How the index works

- **Pages.** `DocumentRepository` walks each configured repository, which Docker mounts read-only. A repository whose
  directory is missing is reported as unavailable; the others are served. `index.md` and `log.md` are navigation and are
  not searched, nor are the pages of a [left-out folder](#leaving-folders-out-of-search).
- **Sections.** `SectionChunker` makes one entry per heading. A section under 200 characters is merged with a
  neighbour; one over 6,000 is split at a blank line. One more entry per page holds its title, description and tags. Other
  front matter keys are not searched.
- **Search.** `KnowledgeIndexService` keeps a Lucene index in memory. Keywords match the text and, with double weight,
  the file name and headings. Embeddings come from Ollama or OpenRouter and are cached on disk by content, so a restart
  embeds only changed sections.

## Measuring search quality

kb-server's evaluation runs the queries of `tools/retrieval-evals/oms-golden-queries.yaml`, a file of this repository, and
reports recall@5 (is a right page among the first five?) and MRR (how far up is it?). The file has two sets:

- **`queries`**: 52 golden queries, at least one per top-level section. The evaluation fails below recall@5 of 0.90 or an MRR of
  0.80 with keyword search ([NFR-009](../capabilities/non-functional-requirements/NFR-009-knowledge-retrieval-quality.md)).
- **`everyday`**: 30 queries in the words of someone who does not know our terms. They have no floor.

```bash
cd ../knowledge-server/kb-server
./gradlew test --tests '*RetrievalEvalTest' \
  -Pkb.eval.repository=oms-knowledge-base=../../oms/oms-knowledge-base \
  -Pkb.eval.golden=../../oms/tools/retrieval-evals/oms-golden-queries.yaml \
  -Pkb.eval.search-exclude=storyboards
```

The report is in `build/test-results/test`, in the file of `RetrievalEvalTest`.

**With embeddings.** Add `-Pkb.eval.embeddings=openrouter`, with `OPENROUTER_API_KEY` in the environment, or
`-Pkb.eval.embeddings=ollama`. The evaluation then also measures semantic and hybrid search. **With OpenRouter the text of all
searched pages and the queries are sent to OpenRouter**, as [above](#embeddings-ollama-or-openrouter).

Measured on 30 December 2026 with `baai/bge-m3` (KS-0019), as recall@5 / MRR:

| Set | Keyword | Semantic | Hybrid |
|---|---|---|---|
| Golden | 1.000 / 0.897 | 0.962 / 0.797 | 1.000 / 0.899 |
| Everyday | 0.333 / 0.212 | 0.700 / 0.471 | 0.700 / 0.476 |

Embeddings add almost nothing when a query uses the words of the pages, and a lot when it does not. What was tried to improve
this is in the [suggestions](../semantic-layer/semantic-suggestions.md#rejected-experiments-with-embeddings).

### Agent evals

`tools/agent-evals/oms-kb-agent-evals.yaml` holds questions with expected facts for the server's agent evals, in which
Claude answers through the MCP tools. Its header has the command. The run needs the server and an API key.

## OpenWiki, the second repository

`openwiki/` at the root of this repository is the generated code wiki. Its pages describe the code as it is;
specifications, requirements and decisions are in this knowledge base, and the spec workflow cites this one. Use
`repository: oms-knowledge-base` or `repository: openwiki` to search only one of them.

The same pages are published read-only to the [GitHub wiki](https://github.com/tbaderts/oms/wiki) by
`.github/workflows/openwiki-wiki-publish.yml`, when `openwiki/` changes on `main` or on a manual run.

- **Conversion.** `tools/docs-check/wiki-publish.mjs` flattens the pages (`oms-core/components.md` becomes
  `oms-core-components`), rewrites links and adds a sidebar. A broken link fails the run and leaves the wiki as it was.
- **Edits in the wiki are lost.** Each run replaces the wiki as a whole.
- **One-time setup.** GitHub creates the wiki's git repository when its first page is saved, so save any page in the Wiki
  tab before the first run.
- **If GitHub refuses the push (403),** store a fine-grained token with Contents read and write as a secret and use it
  in the workflow's `GH_TOKEN` line.
