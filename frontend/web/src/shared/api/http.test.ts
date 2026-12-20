import { describe, expect, it } from "vitest";
import type { paths } from "./generated/core-app-platform";
import { FakeGateway } from "./fake-gateway";
import { createApiClient, ProblemError } from "./http";

function problem(status: number, body: object, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify({ status, ...body }), {
    status,
    headers: { "Content-Type": "application/problem+json", ...headers },
  });
}

function clientFor(gateway: FakeGateway) {
  return createApiClient<paths>({ baseUrl: "http://gateway.test", fetch: gateway.fetch });
}

async function errorOf(call: Promise<unknown>): Promise<ProblemError> {
  try {
    await call;
  } catch (error) {
    if (error instanceof ProblemError) return error;
    throw error;
  }
  throw new Error("expected a ProblemError, but the call succeeded");
}

describe("createApiClient", () => {
  it("returns the typed body of a 2xx answer", async () => {
    const gateway = new FakeGateway(() => Response.json({ app: "core-app", version: "0.1.0" }));

    const { data } = await clientFor(gateway).GET("/api/v1/platform/ping");

    expect(data?.app).toBe("core-app");
    expect(gateway.requests[0]?.url).toBe("http://gateway.test/api/v1/platform/ping");
  });

  it("turns a 409 problem into a ProblemError with code and traceId", async () => {
    const gateway = new FakeGateway(() =>
      problem(409, { code: "CONFLICT", title: "Conflict", traceId: "4bf92f3577b34da6" }),
    );

    const error = await errorOf(clientFor(gateway).GET("/api/v1/platform/ping"));

    expect(error.status).toBe(409);
    expect(error.code).toBe("CONFLICT");
    expect(error.traceId).toBe("4bf92f3577b34da6");
    expect(error.retryAfter).toBeUndefined();
  });

  it("turns a 429 problem into a ProblemError with retryAfter in seconds", async () => {
    const gateway = new FakeGateway(() =>
      problem(429, { code: "RATE_LIMITED", traceId: "00f067aa0ba902b7" }, { "Retry-After": "3" }),
    );

    const error = await errorOf(clientFor(gateway).GET("/api/v1/platform/ping"));

    expect(error.status).toBe(429);
    expect(error.code).toBe("RATE_LIMITED");
    expect(error.traceId).toBe("00f067aa0ba902b7");
    expect(error.retryAfter).toBe(3);
  });

  it("turns a non-problem error into a ProblemError with code UNKNOWN and the header trace id", async () => {
    const gateway = new FakeGateway(
      () => new Response("Bad Gateway", { status: 502, headers: { "X-Trace-Id": "abc123" } }),
    );

    const error = await errorOf(clientFor(gateway).GET("/api/v1/platform/ping"));

    expect(error.status).toBe(502);
    expect(error.code).toBe("UNKNOWN");
    expect(error.traceId).toBe("abc123");
  });
});
