import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import type { paths } from "../shared/api/generated/core-app-platform";
import { FakeGateway } from "../shared/api/fake-gateway";
import { createApiClient } from "../shared/api/http";
import { HomePage } from "./home-page";

function clientAnswering(answer: () => Response) {
  return createApiClient<paths>({
    baseUrl: "http://gateway.test",
    fetch: new FakeGateway(answer).fetch,
  });
}

describe("HomePage", () => {
  it("shows the ping answer of core-app", async () => {
    const client = clientAnswering(() =>
      Response.json({ app: "core-app", version: "0.1.0", time: "2026-12-20T08:00:00Z" }),
    );

    render(<HomePage client={client} />);

    expect(await screen.findByText("core-app 0.1.0")).toBeInTheDocument();
  });

  it("shows the problem code and trace id when the ping fails", async () => {
    const client = clientAnswering(() =>
      Response.json(
        { status: 429, code: "RATE_LIMITED", traceId: "00f067aa0ba902b7" },
        { status: 429, headers: { "Content-Type": "application/problem+json" } },
      ),
    );

    render(<HomePage client={client} />);

    expect(await screen.findByRole("alert")).toHaveTextContent(
      "RATE_LIMITED (trace 00f067aa0ba902b7)",
    );
  });
});
