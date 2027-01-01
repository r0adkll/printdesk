import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import tailwindcss from "@tailwindcss/vite";

// Dev: `npm run dev` serves the UI on :5173 and proxies the API to the Ktor server.
// Build: `npm run build` emits dist/, which the server serves at / (see the Dockerfile).
// PRINTDESK_API overrides the server the dev proxy points at.
const api = process.env.PRINTDESK_API ?? "http://localhost:8080";

export default defineConfig({
  plugins: [react(), tailwindcss()],
  resolve: { alias: { "@": new URL("./src", import.meta.url).pathname } },
  server: {
    port: 5173,
    // Not `changeOrigin`: the live connection is refused unless its Origin matches the Host it arrives with.
    proxy: { "/api": { target: api, ws: true }, "/auth": api, "/healthz": api },
  },
  build: { outDir: "dist", sourcemap: false },
});
