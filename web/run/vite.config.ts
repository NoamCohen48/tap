import { createHash } from "node:crypto";
import { fileURLToPath } from "node:url";
import react from "@vitejs/plugin-react";
import { defineConfig, type Plugin } from "vite";

const at = (path: string) => fileURLToPath(new URL(path, import.meta.url));

// The daemon carries the build (`:host:daemon:processResources`) and puts one run in it, so the page is one
// file: it opens from a disk, without a server. What a test or an app said is untrusted, so the
// page may run only its own script and can send or fetch nothing.
export default defineConfig({
  plugins: [react(), oneFile()],
  resolve: { alias: { "@parts": at("../parts"), "@gen": at("src/gen") } },
  build: { outDir: "build", emptyOutDir: true, modulePreload: false, assetsInlineLimit: Infinity },
});

function oneFile(): Plugin {
  return {
    name: "one-file",
    enforce: "post",
    apply: "build",
    generateBundle(_, bundle) {
      let page = "";
      let script = "";
      let style = "";
      for (const [name, file] of Object.entries(bundle)) {
        if (name === "index.html" && file.type === "asset") page = String(file.source);
        else if (file.type === "chunk" && !script) script = file.code;
        else if (name.endsWith(".css") && file.type === "asset" && !style) style = String(file.source);
        else throw new Error(`the page would need a second file: ${name}`);
        delete bundle[name];
      }
      // Neither may end its own element.
      script = script.trim().replaceAll("</script", "<\\/script").replaceAll("<!--", "\\x3C!--");
      style = style.trim();
      if (/<\/style|url\(|@import/i.test(style)) throw new Error("the style ends its element or loads something");
      const hash = (text: string) => `'sha256-${createHash("sha256").update(text).digest("base64")}'`;
      const policy = `default-src 'none'; script-src ${hash(script)}; style-src ${hash(style)}; img-src data: blob:; base-uri 'none'; form-action 'none'`;
      page = page
        .replace(/\s*<script type="module"[^>]*src=[^>]*><\/script>/, "")
        .replace(/\s*<link rel="stylesheet"[^>]*>/, "")
        // Functions, because a string would have its $ read as a pattern.
        .replace(/<meta charset="utf-8" \/>/, (charset) => `${charset}\n    <meta http-equiv="Content-Security-Policy" content="${policy}" />`)
        .replace("</head>", () => `  <style>${style}</style>\n  </head>`)
        .replace("</body>", () => `  <script type="module">${script}</script>\n  </body>`);
      if (page.split("@TAP_RECORD@").length !== 2) throw new Error("the page must have one place for the record");
      if (!page.includes("Content-Security-Policy") || /<(script|link)[^>]*(src=|stylesheet)/.test(page.replace(script, ""))) throw new Error("the page is not whole");
      this.emitFile({ type: "asset", fileName: "run.html", source: page });
    },
  };
}
