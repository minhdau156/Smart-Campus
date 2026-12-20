# Task 19: Web scaffold + generated API types - learning note

> Task: [task19.md](../../../tasks/platform/task19.md) · Commit: not committed yet · Date: 2026-12-20

## In one minute

Until now, Smart Campus was only a backend. This task adds the website's starting point:
`frontend/web`, an almost empty React app. It already does three important things. It builds,
lints and tests with one command each. It calls the backend through the gateway. And it uses
**TypeScript types made from the backend's API docs**, so a wrong URL or a wrong field name is an
error when you build, not a surprise in the browser. Every later module (registration, grades,
...) adds its pages on top of this.

```mermaid
flowchart LR
  B1["B1 Backend tests<br/>export OpenAPI JSON"] -->|docs/api/*.json| G1["G1 npm run gen:api<br/>openapi-typescript"]
  G1 -->|generated/*.ts| C1["C1 http.ts<br/>typed fetch client"]
  C1 --> H1["H1 HomePage<br/>shows the ping"]
  H1 -->|/api/v1/platform/ping| V1["V1 Vite dev proxy<br/>localhost:5173"]
  V1 -->|forwards /api| GW["GW Gateway<br/>localhost:8080"]
```

## The files

### `frontend/web/package.json` and `package-lock.json`
- **What it does:** lists the libraries and the scripts.
- **Key lines:**
  ```json
  "build": "tsc --noEmit && vite build",
  "lint": "eslint . && prettier --check .",
  "test": "vitest run",
  "gen:api": "node scripts/gen-api.mjs && prettier --write src/shared/api/generated"
  ```
  `tsc --noEmit` only *checks* the types. Vite does the real building, but Vite does not check
  types, so we run both. `lint` fails on bad code *and* on bad formatting.
- **Every version is exact** (`"react": "19.3.1"`, no `^`). The spec forbids floating versions.
  We used `npm install --save-exact`. `package-lock.json` records the exact versions of
  *all* sub-dependencies too, and `npm ci` installs exactly those.
- **Like in Maven:** `package.json` is the `pom.xml`. The scripts are like Maven goals.
  `package-lock.json` has no exact Maven equivalent: it freezes the whole dependency tree.

### `frontend/web/index.html`, `src/main.tsx`
- **What they do:** `index.html` is the one HTML page, with an empty `<div id="root">`.
  `main.tsx` starts React inside that div and shows `HomePage`.
- **Key line:** `<HomePage client={createApiClient<paths>()} />`. The page *receives* its API
  client. It does not create it. This is dependency injection, like constructor injection in
  Spring. It lets the test give the page a fake client.

### `frontend/web/tsconfig.json`
- **What it does:** TypeScript settings. `"strict": true` (the spec requires it) turns on all
  the safety checks, for example "this value can be `undefined`". `noUncheckedIndexedAccess` makes
  `list[0]` possibly `undefined`, which is true at run time.

### `frontend/web/vite.config.ts`
- **What it does:** settings for Vite (the dev server and builder) and for Vitest (the test runner).
- **Key lines:**
  ```ts
  proxy: { "/api": "http://localhost:8080" },
  test: { environment: "jsdom", setupFiles: ["src/test-setup.ts"] },
  ```
  The **proxy**: the browser calls `localhost:5173/api/...`, and Vite forwards it to the gateway.
  The browser sees only one address, so there is no CORS problem (the browser's cross-origin rule).
  **jsdom** is a fake browser inside Node, so tests can render React without a real browser.

### `frontend/web/eslint.config.js`, `.prettierrc.json`, `.prettierignore`
- **What they do:** **ESLint** finds code mistakes (for example `any`, or wrong React hook use).
  **Prettier** formats the code the same way every time. `eslint-config-prettier` turns off the
  ESLint rules that would fight with Prettier.
- **Key line:** `ignores: [..., "src/shared/api/generated"]`. Generated code is not linted. We did
  not write it, so lint warnings there would be noise.

### `frontend/web/scripts/gen-api.mjs`
- **What it does:** reads every `docs/api/*.json` file (the OpenAPI files the backend exports in
  T9) and writes one TypeScript file per JSON file into `src/shared/api/generated/`.
- **Why a script, not the `openapi-typescript` command:** the command takes one input file. The
  script finds all the files by itself, so a new backend app needs no change here.
- **Key lines:**
  ```js
  const ast = await openapiTS(new URL(name, docsDir));
  writeFileSync(..., header + astToString(ast));
  ```
  `header` is the line "GENERATED ... Do not edit". The script deletes the folder first, so a
  removed API file also loses its types.

### `frontend/web/src/shared/api/generated/*.ts` (3 files)
- **What they are:** the made types. For example, `paths["/api/v1/platform/ping"]` describes the
  ping call, and `components["schemas"]["Ping"]` is `{ app?: string; time?: string; version?: string }`.
- **They are committed to git.** The spec plans a CI check (T20): it runs `gen:api` again, and
  `git diff --exit-code` fails if the committed types are out of date.

### `frontend/web/src/shared/api/http.ts`
- **What it does:** the one HTTP client that all pages use. It is built on **openapi-fetch**, a
  small `fetch` wrapper from the openapi-typescript project. Our part:
  - `ProblemError`: every error answer becomes one of these. It has `status`, `code` (e.g.
    `CONFLICT`), `traceId` and `retryAfter`.
  - A **middleware** (code that runs on every answer). If the answer is not OK, it throws a `ProblemError`.
- **Key lines:**
  ```ts
  body.code ?? "UNKNOWN",
  body.traceId ?? response.headers.get("X-Trace-Id") ?? undefined,
  retryAfterSeconds(response),
  ```
  The code comes from the problem JSON (spec E1). An answer that is not problem JSON (e.g. a
  "502 Bad Gateway" text page) gets `UNKNOWN`. The trace id comes from the body, or else from the
  `X-Trace-Id` header that every app sends (T8). `Retry-After` is a number of seconds, because
  the gateway sends seconds (`RateLimitedProblemFilter`).
- **Why it matters:** pages can switch on `error.code` and show the trace id. With the trace id,
  you can find the request in Grafana (T16, T17).

### `frontend/web/src/shared/api/http.test.ts` and `fake-gateway.ts`
- **What they do:** 4 tests: a 2xx answer gives typed data; a **409** gives `code` and `traceId`; a
  **429** gives `retryAfter = 3`; a non-JSON 502 gives `UNKNOWN` and the header trace id.
- **`FakeGateway`:** a named fake class (a project rule) that stands in for the network. It also
  remembers the requests, so the test can check the URL.

### `frontend/web/src/shell/home-page.tsx` and `home-page.test.tsx`
- **What they do:** the home page calls `/api/v1/platform/ping` and shows "core-app 0.1.0 answered
  at ...". On failure, it shows e.g. "RATE_LIMITED (trace 00f0...)" in a `role="alert"` box.
- **Key idea:** the page state is a **union type**: `loading`, `answered` or `failed`. TypeScript
  then makes sure we only read `ping` when the state is `answered`.
- The test renders the page with a fake client, then waits for the text (`findByText`).

### `frontend/web/src/test-setup.ts`
- Adds jest-dom's checks, such as `toBeInTheDocument()`, to Vitest.

### `frontend/web/src/modules/.gitkeep`
- Git does not store empty folders. This empty file keeps `src/modules` (for later module pages)
  in the repo. `src/shell` and `src/shared` already have files.

### Task and spec files (`tasks/platform/task19.md`, `tasks/todo.md`, `tasks/plan.md`, `SPEC-platform.md`)
- T19 ticked, P2 and A1 ticked, and the TypeScript version decision written in the Tech Stack table.

## Decisions and why

| Decision | Options | Why this one |
|---|---|---|
| TypeScript 5.9.3 | 7.1.2 (newest), 6.0.3 | typescript-eslint 8.76 supports TS below 6.1, and openapi-typescript 7.13 asks for TS 5. 5.9.3 is the newest version that all tools support. |
| `openapi-fetch` for the client | write our own typed fetch | It reads the generated `paths` type directly, so a wrong path fails `tsc`. Writing that typing by hand is hard. |
| Files written by hand, not `npm create vite` | the template | The template writes `^` versions and demo files that we would delete. |
| `lint` also runs `prettier --check` | a separate script | One command for CI and for P2. |
| Generated types committed | generate at build time | The spec's CI check compares them with git. |
| Client passed in as a prop | create it inside the page | The test can use a fake client without mocking a module. |

## Problems we hit

1. **Peer version conflict:** the newest TypeScript (7.x) is outside the version ranges of two
   tools. We chose 5.9.3 (see Decisions).
2. **Prettier formatting:** the first `lint` run found 2 files not formatted. `prettier --write` fixed them.
3. **Docker was not running** for the manual check. We started Docker Desktop and the `apps` profile.

## How we checked it works

- RED first: `npm test` failed with "Failed to resolve import ./http", then "./home-page".
- GREEN: 6 tests pass (4 for the client, 2 for the page).
- Verify command from a clean `npm ci`: `gen:api`, `lint`, `test`, `build` all passed. `gen:api`
  run again gave the same files.
- Type check proof: a temporary file calling `GET("/api/v1/platform/pong")` failed `tsc` with
  `'"/api/v1/platform/pong"' is not assignable to '"/api/v1/platform/ping"'`. We then deleted it.
- Browser: `apps` profile + `npm run dev`. http://localhost:5173 showed "core-app 0.1.0-SNAPSHOT
  answered at 2026-12-20T08:29:55Z". The only console error was a 404 for `/favicon.ico`.
- The backend code was not changed in this task.

## Words to know

| Word | Meaning in simple words |
|---|---|
| Vite | The dev server and build tool for the website. |
| Vitest | The test runner. It uses Vite's settings. |
| jsdom | A fake browser that runs inside Node, for tests. |
| OpenAPI | A JSON description of a REST API: paths, inputs and answers. |
| openapi-typescript | Turns an OpenAPI file into TypeScript types. |
| Dev proxy | The dev server forwards some URLs (`/api`) to another server. |
| Middleware | Code that runs on every request or answer, e.g. to turn errors into exceptions. |
| Union type | A type that is one of several shapes, e.g. `loading` or `answered` or `failed`. |
| Peer dependency | A library that a package needs, but which you install yourself, in a version it accepts. |

## Test yourself

1. Why does `build` run `tsc --noEmit` before `vite build`?
2. Why does the browser call `localhost:5173/api/...` and not the gateway on port 8080?
3. What does a page show when the gateway answers 429, and where do the parts come from?
4. Why are the generated files committed, even though a script can make them again?
5. Why does `HomePage` take `client` as a prop?

<details>
<summary>Answers</summary>

1. Vite only removes the types and does not check them. `tsc --noEmit` checks them, so a type
   error (e.g. a wrong API path) stops the build.
2. Same address for the page and the API means no CORS problem. Vite forwards `/api` to 8080.
3. "RATE_LIMITED (trace ...)". `code` and `traceId` come from the problem JSON. `retryAfter` (in
   seconds) comes from the `Retry-After` header.
4. So a CI check can run `gen:api` again and fail when the backend API changed but the types did
   not. That makes API changes visible in code review.
5. So a test can pass a client with a fake network (`FakeGateway`). This is dependency injection.

</details>

## Learn more

- [Vite: Server options (proxy)](https://vite.dev/config/server-options.html#server-proxy): how `/api` is forwarded.
- [Vitest: Environment](https://vitest.dev/guide/environment.html): running tests in jsdom.
- [openapi-typescript](https://openapi-ts.dev/introduction): generating types from OpenAPI.
- [openapi-fetch](https://openapi-ts.dev/openapi-fetch/): the typed client and its middleware.
- [typescript-eslint: Getting started](https://typescript-eslint.io/getting-started/): the flat ESLint config.
- [Testing Library: Queries](https://testing-library.com/docs/queries/about/): `findByText`, `findByRole`.
- [TypeScript: `strict`](https://www.typescriptlang.org/tsconfig/#strict): what strict mode checks.
