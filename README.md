# IntelliDocs AI

> A multi-tenant **Retrieval-Augmented Generation (RAG)** document assistant built in Java 21 / Spring Boot. Upload documents, then ask questions in natural language and get grounded, **cited** answers drawn from your own documents — with honest "I don't know" when the answer isn't there.

<p>
  <img alt="Java" src="https://img.shields.io/badge/Java-21-orange">
  <img alt="Spring Boot" src="https://img.shields.io/badge/Spring%20Boot-3.3-brightgreen">
  <img alt="PostgreSQL" src="https://img.shields.io/badge/PostgreSQL-16%20%2B%20pgvector-blue">
  <img alt="RabbitMQ" src="https://img.shields.io/badge/RabbitMQ-async-ff6600">
  <img alt="Ollama" src="https://img.shields.io/badge/LLM-Ollama%20(local)-yellowgreen">
</p>

---

## What it is

IntelliDocs is a production-shaped RAG platform: documents are ingested asynchronously, chunked, embedded into vectors, and made searchable; questions are answered by retrieving the most relevant chunks and having a local LLM generate an answer **grounded only in those chunks**. Every answer records exactly which document chunks it used, so answers are **traceable back to their source** — essential for regulated domains like finance and legal.

**Highlights**

- 🔐 **Multi-tenant** with JWT auth — every document, search, and conversation is scoped to a tenant
- ⚡ **Async ingestion** via RabbitMQ — uploads return `202 Accepted` immediately; processing happens off the request thread, with a Dead Letter Queue for failures
- 🔎 **Hybrid search** — semantic (pgvector cosine) + lexical (PostgreSQL full-text / BM25-style) fused with **Reciprocal Rank Fusion (RRF)**
- 🎯 **Calibrated relevance threshold** — weak matches are filtered out before they reach the LLM, reducing hallucination
- 🧩 **Boundary-aware chunking** — splits on paragraph boundaries so a section stays whole, instead of blind fixed-size cuts
- 💬 **Conversational** — follow-up questions reuse conversation history, so "can I carry *it* over?" resolves correctly
- 📎 **Citations** — each answer links to the exact source chunks it drew from, with relevance scores
- 🏠 **Runs fully locally** — Ollama for embeddings and generation; no paid API required

---

## Architecture

```mermaid
flowchart TB
    Client([Client / API Consumer])

    subgraph API["Spring Boot API — Java 21"]
        direction TB
        Sec["JWT Auth Filter + Tenant Filter"]
        DC["DocumentController"]
        CC["ConversationController"]
        Sec --> DC
        Sec --> CC
    end

    Client -->|"upload / ask (Bearer JWT)"| Sec

    subgraph INGEST["Ingestion Pipeline (async)"]
        direction TB
        MQ[("RabbitMQ — document.ingestion + DLQ")]
        Consumer["DocumentIngestionConsumer"]
        Tika["TikaService — extract text"]
        Chunk["ChunkingService — paragraph-aware"]
        Embed1["EmbeddingService — 768-dim vectors"]
        MQ --> Consumer --> Tika --> Chunk --> Embed1
    end

    DC -->|"SHA-256 dedup → save → 202 Accepted"| MQ

    subgraph RAG["RAG Query Pipeline (sync)"]
        direction TB
        ConvSvc["ConversationService.chat()"]
        Search["SearchService — semantic + BM25 + RRF, threshold 0.45"]
        Prompt["PromptBuilderService — context + history + guard"]
        Chat["ChatService — answer generation"]
        ConvSvc --> Search --> Prompt --> Chat
    end

    CC --> ConvSvc

    subgraph DATA["Data Stores"]
        direction TB
        PG[("PostgreSQL 16 + pgvector — chunks | vectors | tsvector | conversations | messages | sources")]
        Redis[("Redis (cache)")]
    end

    Embed1 --> PG
    Search --> PG
    ConvSvc --> PG

    Ollama{{"Ollama local LLM — nomic-embed-text 768d · gemma3"}}
    Embed1 -.embed.-> Ollama
    Search -.embed query.-> Ollama
    Chat -.generate.-> Ollama
```

---

## Tech stack

| Layer | Technology |
|---|---|
| Language / framework | Java 21, Spring Boot 3.3 |
| Persistence | PostgreSQL 16 + **pgvector** (vector similarity), Flyway (migrations) |
| Vector / lexical search | pgvector cosine distance + PostgreSQL `tsvector` full-text search |
| Messaging | RabbitMQ (async ingestion + Dead Letter Queue) |
| Caching | Redis |
| Document parsing | Apache Tika |
| Embeddings & LLM | Spring AI + **Ollama** (`nomic-embed-text` 768-dim, `gemma3`) |
| Auth | JWT (stateless), multi-tenancy via request-scoped tenant context |
| Resilience | Resilience4j (retry + circuit breaker around the LLM call) |
| Observability | Spring Actuator (health, metrics, Prometheus), structured logging with correlation IDs |
| API docs | SpringDoc OpenAPI / Swagger UI |

---

## How it works

### Ingestion (asynchronous)

1. Client uploads a document (`POST /api/v1/documents/upload`, multipart).
2. The file is **deduplicated by SHA-256 of its content** (not filename), saved to storage, and a `documents` row is created in `PENDING`.
3. A message is published to RabbitMQ and the API returns **`202 Accepted`** immediately — the caller isn't blocked on processing.
4. `DocumentIngestionConsumer` picks up the message and runs the pipeline:
   **Apache Tika** extracts text → **ChunkingService** splits it on paragraph boundaries → **EmbeddingService** turns each chunk into a 768-dim vector via Ollama → chunks + vectors + a `tsvector` are stored in PostgreSQL.
5. The document is marked `READY` — or `FAILED` and routed to the DLQ if any step throws.

### Query / RAG (synchronous)

1. Client starts or continues a conversation (`POST /api/v1/conversations`).
2. `ConversationService.chat()` orchestrates the turn:
   - Loads recent **conversation history** (for follow-ups)
   - Embeds the question and runs **retrieval** — semantic + lexical, fused with RRF, filtered by a relevance threshold
   - `PromptBuilderService` assembles the prompt: a system instruction (answer only from context; say "I don't know" otherwise), the conversation history, the numbered context chunks, and the question
   - `ChatService` calls the local LLM to **generate** the answer
   - Persists the conversation, the user + assistant messages, and one **citation row per source chunk**
3. Returns the answer **with its citations inline**.

---

## Getting started

### Prerequisites

- **Docker** & Docker Compose
- **Java 21** and **Maven**
- **[Ollama](https://ollama.com)** running locally

### 1. Start the infrastructure

```bash
docker compose up -d        # PostgreSQL + pgvector, RabbitMQ, Redis
```

### 2. Pull the Ollama models

```bash
ollama pull nomic-embed-text   # embeddings (768-dim)
ollama pull gemma3             # answer generation
```

### 3. Configure environment variables

Secrets are **never** committed — they come from the environment:

| Variable | Purpose | Example |
|---|---|---|
| `JWT_SECRET` | JWT signing key (min 64 chars) | *(generate a random 64+ char string)* |
| `DATASOURCE_URL` | PostgreSQL JDBC URL | `jdbc:postgresql://localhost:5432/intellidocs` |
| `DATASOURCE_USERNAME` / `DATASOURCE_PASSWORD` | DB credentials | `intellidocs` / `…` |
| `RABBITMQ_USER` / `RABBITMQ_PASS` | RabbitMQ credentials | `intellidocs` / `…` |
| `REDIS_PASSWORD` | Redis password | `…` |
| `STORAGE_PATH` | Where uploaded files are stored | `/tmp/intellidocs/uploads` |

### 4. Run the application

```bash
mvn spring-boot:run
```

The API comes up at `http://localhost:8080`. Swagger UI: `http://localhost:8080/swagger-ui.html`.

> **Note:** the current `docker-compose.yml` brings up the backing services; running the Spring Boot app itself is the `mvn spring-boot:run` step above. Bundling the app into Compose for a single `docker compose up` is on the roadmap.

---

## API reference (key endpoints)

All endpoints require a `Bearer <JWT>` header except register/login.

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/api/v1/auth/register` | Register a user + tenant |
| `POST` | `/api/v1/auth/login` | Obtain a JWT |
| `POST` | `/api/v1/documents/upload` | Upload a document (async ingestion) |
| `GET` | `/api/v1/documents/{id}` | Document status (`PENDING` / `READY` / `FAILED`) |
| `GET` | `/api/v1/search/semantic?query=…` | Semantic search (threshold-filtered, scored) |
| `GET` | `/api/v1/search/hybrid?query=…` | Hybrid search (semantic + lexical, RRF) |
| `POST` | `/api/v1/conversations` | Start a conversation — returns the answer **+ citations** |
| `POST` | `/api/v1/conversations/{id}/messages` | Ask a follow-up (uses conversation memory) |
| `GET` | `/api/v1/conversations` | List your conversations |
| `GET` | `/api/v1/conversations/{id}` | Full message history |

**Example — ask a question**

```bash
curl -X POST http://localhost:8080/api/v1/conversations \
  -H "Authorization: Bearer $JWT" \
  -H "Content-Type: application/json" \
  -d '{ "question": "how do I report a security incident" }'
```

```jsonc
{
  "conversationId": "…",
  "messageId": "…",
  "answer": "Employees must report any suspected security incident, phishing attempt, or lost device to the security team immediately.",
  "sources": [
    { "chunkId": "…", "documentId": "…", "score": 0.56, "preview": "SECTION 7: INFORMATION SECURITY …" }
  ]
}
```

---

## Design decisions worth calling out

- **Async ingestion over RabbitMQ, not `@Async`** — durability, retry, and a Dead Letter Queue; a dropped embedding call marks the document `FAILED` and can be retried rather than silently lost.
- **Content-hash deduplication** — the same file uploaded twice (any filename) is detected by SHA-256 of its bytes.
- **Hybrid search + RRF** — semantic and lexical scores live on incompatible scales; Reciprocal Rank Fusion merges them by *rank*, so a chunk both paths agree on rises to the top.
- **Model-specific, calibrated threshold** — the relevance cutoff (0.45) was tuned from **live query-to-document scores** for the embedding model in use, not guessed; it filters obvious noise while the prompt's "I don't know" instruction catches plausible-but-wrong matches.
- **Boundary-aware chunking** — splitting on paragraphs keeps a whole section together, which produces more coherent context than a blind fixed-size window, even when the raw similarity score is marginally lower. *Completeness beats a slightly higher score.*
- **Citations as first-class data** — a `message_sources` table links every answer to the chunks it used, so answers are auditable back to the source document.
- **Thin controllers, service-layer orchestration** — the RAG flow lives in `ConversationService`; controllers only handle the web concern and map to DTOs.

---

## Project status

A complete, working conversational RAG system: upload → multi-turn chat → grounded, cited answers, all running locally.

| Area | Status |
|---|---|
| Auth, multi-tenancy, upload, async ingestion | ✅ |
| Semantic + lexical + hybrid (RRF) search | ✅ |
| Real embeddings, calibrated threshold, boundary-aware chunking | ✅ |
| RAG generation + hallucination guard | ✅ |
| Conversation persistence, citations, memory | ✅ |
| REST API for conversations | ✅ |
| Streaming responses (SSE), rate limiting, observability dashboards | 🔜 |
| Single-command `docker compose up` (incl. the app), CI, deployment | 🔜 |

---

## License

For portfolio / educational use.
