import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import type { paths } from "./shared/api/generated/core-app-platform";
import { createApiClient } from "./shared/api/http";
import { HomePage } from "./shell/home-page";

const root = document.getElementById("root");
if (!root) {
  throw new Error('index.html has no <div id="root">; expected it as the React mount point');
}

createRoot(root).render(
  <StrictMode>
    <HomePage client={createApiClient<paths>()} />
  </StrictMode>,
);
