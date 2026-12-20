import createClient, { type Client, type Middleware } from "openapi-fetch";

/** Any error answer from the backend. Switch on `code`, never on the message text. */
export class ProblemError extends Error {
  constructor(
    readonly status: number,
    /** Stable machine code from the problem body, e.g. CONFLICT; UNKNOWN when the body has none. */
    readonly code: string,
    /** Quote it in bug reports: it finds the request in Grafana (Tempo and Loki). */
    readonly traceId: string | undefined,
    /** Seconds to wait before trying again; set on 429 answers from the gateway's rate limiter. */
    readonly retryAfter: number | undefined,
    message: string,
  ) {
    super(message);
    this.name = "ProblemError";
  }
}

interface ProblemBody {
  code?: string;
  title?: string;
  detail?: string;
  traceId?: string;
}

async function readProblemBody(response: Response): Promise<ProblemBody> {
  const type = response.headers.get("Content-Type") ?? "";
  if (!type.includes("json")) return {};
  try {
    return (await response.clone().json()) as ProblemBody;
  } catch {
    return {};
  }
}

function retryAfterSeconds(response: Response): number | undefined {
  const seconds = Number.parseInt(response.headers.get("Retry-After") ?? "", 10);
  return Number.isNaN(seconds) ? undefined : seconds;
}

async function toProblemError(response: Response): Promise<ProblemError> {
  const body = await readProblemBody(response);
  return new ProblemError(
    response.status,
    body.code ?? "UNKNOWN",
    body.traceId ?? response.headers.get("X-Trace-Id") ?? undefined,
    retryAfterSeconds(response),
    body.detail ?? body.title ?? `HTTP ${response.status}`,
  );
}

const throwOnProblem: Middleware = {
  async onResponse({ response }) {
    if (!response.ok) throw await toProblemError(response);
    return undefined;
  },
};

export interface ApiClientOptions {
  /** Empty in the browser: calls go to the same origin, and Vite's dev proxy forwards /api. */
  baseUrl?: string;
  fetch?: (request: Request) => Promise<Response>;
}

/** A fetch client whose paths, query and answers are checked against the generated `paths`. */
export function createApiClient<Paths extends object>(
  options: ApiClientOptions = {},
): Client<Paths> {
  const client = createClient<Paths>(options);
  client.use(throwOnProblem);
  return client;
}
