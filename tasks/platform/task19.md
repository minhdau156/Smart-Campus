# T19: Web scaffold + generated API types

> Module `platform` · Phase 5: Web scaffold, CI, handover · [All tasks](../todo.md) · [Spec](../../SPEC-platform.md) · [Plan](../plan.md)
> [← T18](task18.md) · [T20 →](task20.md)

`Scope M · Depends on: T15 · Closes: P2, A1 (frontend part)`

**Goal:** an empty web app that builds and talks to the gateway, using API types generated from the backend docs.

**Subtasks**
- [x] **19.1** Scaffold `frontend/web` with Vite + React + TypeScript (pinned versions, `strict: true`).
- [x] **19.2** Add ESLint + Prettier and the `lint` and `format` scripts.
- [x] **19.3** Add Vitest + Testing Library (jsdom) and the `test` script.
- [x] **19.4** Add the Vite dev proxy `/api` → `http://localhost:8080`, and create the empty folders `src/shell`, `src/modules` and `src/shared`.
- [x] **19.5** Add a `gen:api` script that runs `openapi-typescript` over `docs/api/*.json` into
  `src/shared/api/generated/`. Exclude that folder from linting, and mark it "generated, do not edit".
- [x] **19.6** Write `src/shared/api/http.ts`: a fetch client typed by the generated paths that
  turns problem responses into a `ProblemError` with `code`, `traceId` and, for 429, `retryAfter`.
  Unit-test a 409 and a 429.
- [x] **19.7** Make the home page call `/api/v1/platform/ping` and show the result. Check it in the browser.

**Done when**
- [x] `lint`, `test` and `build` all pass, and the ping call is type-checked against the generated types
- [x] `ProblemError` carries `code`, `traceId` and `retryAfter` (tested)
- [x] With the backend running, the page shows the ping result

**Verify**
- [x] `npm --prefix frontend/web run gen:api && npm --prefix frontend/web run lint && npm --prefix frontend/web run test && npm --prefix frontend/web run build`
- [x] Manual check at http://localhost:5173
  *(2026-12-20, `apps` profile + `npm run dev`: the page showed "core-app 0.1.0-SNAPSHOT answered at
  2026-12-20T08:29:55Z" through the Vite proxy. The only console error is a 404 for `/favicon.ico`.
  Versions: TypeScript 5.9.3, not 7.x, because typescript-eslint and openapi-typescript do not
  support TS 6+ yet. The client uses `openapi-fetch` (types from the generated `paths`).)*

**Files:** `frontend/web/package.json`, `vite.config.ts`, `src/main.tsx`, `src/shared/api/http.ts`, `src/shared/api/http.test.ts` (+ generated config and types)

---

## Definition of Done (applies to every task)

`./mvnw verify` is green (plus the frontend checks, if touched). No new suppressions and no
disabled tests. If a decision changed, the spec was updated first. The spec's success-criterion
ids that this task closes are ticked in [SPEC-platform.md](../../SPEC-platform.md).
