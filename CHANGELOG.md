# Changelog

## 0.3.1 — 2027-01-01

- Built on TalaDB engine v0.14.0. No API, storage format or C ABI change (ABI 2): databases written by 0.3.0 open unchanged, and 0.3.0 can still open them afterwards. Details: [engine changelog](https://github.com/taladb/taladb/blob/main/CHANGELOG.md#0140--2027-01-01).
- The engine's new backup and restore functions are not available in this package. They make the native library about 7% larger (arm64-v8a: 3.5 MB to 3.7 MB).
- Tests: 12 new tests cover vector query options, decoding of index and build states, argument checks, grouping, and building a vector index by hand. Thanks to [@diversity-health-networx](https://github.com/diversity-health-networx) ([#22](https://github.com/taladb/taladb-kotlin/pull/22)).

## 0.3.0 — 2026-12-05

- Built on TalaDB engine v0.13.4, a reliability release. It fixes index operations that could act on another collection's index, makes writers take turns again, and stops long-running processes from running out of table names after many HNSW rebuilds. With two or more concurrent writers under `flushEveryWrite = false`, total write throughput is back at 0.13.1 levels, lower than in 0.2.3. No storage format or C ABI change (ABI 2); no index rebuild needed. Details: [engine changelog](https://github.com/taladb/taladb/blob/main/CHANGELOG.md#0134--2026-12-05).
- New: `TalaDB.closeChecked()`. With `flushEveryWrite = false`, closing runs a final flush of batched writes; if that flush fails, `closeChecked()` throws `TalaDBException` with the engine's code (usually `STORAGE`) and message. The database is closed either way: `isClosed` is `true`, later calls throw `IllegalStateException`, and closing again does nothing.
- `close()` is unchanged: it still never throws, so it does not report a failed final flush. Use `closeChecked()`, or call `flush()` before `close()`, when batched writes must be on disk.
- If a migration fails and closing the database then fails too, `TalaDB.open` still throws the migration's error, with the close error attached as suppressed.
- **Behavior change:** `HybridOptions` refuses a negative `candidates`, and `HybridOptions` and `Bm25Options` refuse NaN or infinite numbers. They throw `IllegalArgumentException` when the options object is constructed, even if it is never used. In 0.2.3, a negative `candidates` was ignored, and a NaN or infinity anywhere in `HybridOptions` made `hybridSearch` silently ignore all of its options and use the engine defaults. In `searchText`, a NaN or infinity threw `TalaDBException` at call time. Engine v0.13.4 rejects malformed search options in any case. Valid options behave as before.

## 0.2.3 — 2026-11-21

- Built on TalaDB engine v0.13.3. That engine release fixes React Native on iOS only: the core engine, its Android build and the C ABI are unchanged, so this release behaves like 0.2.2. No API or storage format change; no index rebuild needed. Details: [engine changelog](https://github.com/taladb/taladb/blob/main/CHANGELOG.md#0133--2026-11-21).

## 0.2.2 — 2026-11-20

- Built on TalaDB engine v0.13.2. **If you use encryption, update.** In 0.2.1 and earlier, opening an encrypted database without a passphrase could damage it: from then on the correct passphrase could not open it. Now that open throws `TalaDBException` with code `ENCRYPTION` and writes nothing, as the `passphrase` docs already said. Opening a plaintext database with a passphrase also throws now, instead of leaving a `.taladb-salt` file next to it. A file already damaged by an earlier release is refused with or without the passphrase; the repair needs Rust and is described in the engine changelog.
- `count` with a filter an index fully covers no longer reads documents, and an `aggregate` pipeline that starts with `$match` then `$group` reads only the fields it uses. `updateMany`, `updateOne`, `deleteOne` and `deleteMany` no longer skip a match that another write committed at the same moment. Reads no longer wait behind a queued write; under heavy concurrent reads, writes can be slower than in 0.2.1. An indexed equality query returns each document once, and `aggregate` over `$or`, multi-field `$and` and text-search plans gives the same result on every call. No API, storage format or C ABI change; no index rebuild needed. Details: [engine changelog](https://github.com/taladb/taladb/blob/main/CHANGELOG.md#0132--2026-11-20).

## 0.2.1 — 2026-11-15

- Built on TalaDB engine v0.13.1. Text search now returns the same scores and order for the same query on the same data; before, documents matching three or more query terms could swap places between identical calls. Calling `createVectorIndex` again with HNSW options on an existing index no longer leaves the replaced graph in the vector cache, where it held memory and slowed exact search on large indexes. Results were never affected. No API, storage format or C ABI change; no index rebuild needed. Details: [engine changelog](https://github.com/taladb/taladb/blob/main/CHANGELOG.md#0131--2026-11-15).

## 0.2.0 — 2026-10-30

- Built on TalaDB engine v0.13.0: faster sorted pages, selective queries and exact vector search on large indexes. Sorting a field that holds NaN no longer crashes, and indexed queries on strings containing NUL characters now return what a full scan returns. Details: [engine changelog](https://github.com/taladb/taladb/blob/main/CHANGELOG.md#0130--2026-10-29).
- `0.12.1` on Maven Central was published by mistake: it is 0.1.1 built on engine v0.12.0. Pin `0.2.0` exactly. Version ranges (`+`, `latest.release`) and update tools such as Dependabot and Renovate rank `0.12.1` higher and would pick it.

## 0.1.2 — not released

- Prepared on engine v0.12.1 but never published; its changes are in 0.2.0.

## 0.1.1 — 2026-10-04

- Fixed: leaving a screen no longer freezes the UI while its live queries unsubscribe.
- Fixed: new live queries no longer wait behind running ones, so screens show their content immediately.
- `close()` waits for at most one poll, however many live queries are open.

## 0.1.0 — 2026-10-03

- First release: TalaDB for native Android apps in Kotlin.
- Typed and JSON collections, filters, updates, and secondary, compound, full-text and vector indexes.
- Live queries as `Flow`, with projection.
- BM25 full-text search with stopwords, vector search (flat and HNSW) and hybrid search.
- Encryption at rest and migrations.
- Built on TalaDB engine v0.12.0; `minSdk` 24.
