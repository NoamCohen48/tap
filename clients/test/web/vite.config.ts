import { fileURLToPath } from "node:url";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

const at = (path: string) => fileURLToPath(new URL(path, import.meta.url));

// The build is served by the Python back end (tap_test/static), so it is committed nowhere
// and rebuilt by `bun run build`. The view of one run comes from web/run, bindings included.
export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: { "@parts": at("../../../web/parts"), "@run": at("../../../web/run/src"), "@gen": at("../../../web/run/src/gen") },
    // web/run may have packages of its own; there must be one React in the page.
    dedupe: ["react", "react-dom", "@bufbuild/protobuf"],
  },
  build: {
    outDir: "../tap_test/static",
    emptyOutDir: true,
  },
});
