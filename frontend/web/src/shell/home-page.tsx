import type { Client } from "openapi-fetch";
import { useEffect, useState } from "react";
import type { components, paths } from "../shared/api/generated/core-app-platform";
import { ProblemError } from "../shared/api/http";

type Ping = components["schemas"]["Ping"];

type PingState =
  { kind: "loading" } | { kind: "answered"; ping: Ping } | { kind: "failed"; message: string };

function describeFailure(error: unknown): string {
  if (!(error instanceof ProblemError)) return "The backend cannot be reached";
  return error.traceId ? `${error.code} (trace ${error.traceId})` : error.code;
}

function usePing(client: Client<paths>): PingState {
  const [state, setState] = useState<PingState>({ kind: "loading" });
  useEffect(() => {
    client
      .GET("/api/v1/platform/ping")
      .then(({ data }) => setState({ kind: "answered", ping: data ?? {} }))
      .catch((error: unknown) => setState({ kind: "failed", message: describeFailure(error) }));
  }, [client]);
  return state;
}

export function HomePage({ client }: { client: Client<paths> }) {
  const state = usePing(client);
  return (
    <main>
      <h1>Smart Campus</h1>
      {state.kind === "loading" && <p>Asking the backend…</p>}
      {state.kind === "answered" && (
        <p>
          <strong>{`${state.ping.app} ${state.ping.version}`}</strong> answered at {state.ping.time}
        </p>
      )}
      {state.kind === "failed" && <p role="alert">{state.message}</p>}
    </main>
  );
}
