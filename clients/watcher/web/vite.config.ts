import { fileURLToPath } from "node:url";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

// The build is served by the Python back end (tap_watcher/static), so it is committed nowhere
// and rebuilt by `bun run build`. The shared parts (web/parts) use this page's own bindings.
export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      "@parts": fileURLToPath(new URL("../../../web/parts", import.meta.url)),
      "@gen": fileURLToPath(new URL("src/gen", import.meta.url)),
    },
  },
  build: {
    outDir: "../tap_watcher/static",
    emptyOutDir: true,
  },
});
