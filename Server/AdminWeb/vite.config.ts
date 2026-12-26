import { readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { fileURLToPath, URL } from "node:url";
import { gzipSync } from "node:zlib";
import tailwindcss from "@tailwindcss/vite";
import vue from "@vitejs/plugin-vue";
import { defineConfig } from "vite";

const developmentProxyTarget = process.env.VITE_DEV_PROXY_TARGET ?? "http://127.0.0.1:3000";

export default defineConfig({
  base: "/admin/",
  plugins: [
    vue(),
    tailwindcss(),
    {
      name: "precompress-admin-assets",
      apply: "build",
      enforce: "post",
      async writeBundle({ dir }, bundle) {
        if (!dir) return;
        await Promise.all(Object.keys(bundle).map(async (fileName) => {
          if (!/\.(js|css)$/.test(fileName)) return;
          const path = join(dir, fileName);
          const content = await readFile(path);
          if (content.length >= 1024) await writeFile(`${path}.gz`, gzipSync(content, { level: 9 }));
        }));
      },
    },
  ],
  resolve: {
    alias: { "@": fileURLToPath(new URL("./src", import.meta.url)) },
  },
  server: {
    host: "0.0.0.0",
    port: 5173,
    proxy: {
      "/api": { target: developmentProxyTarget, changeOrigin: true },
      "/health": { target: developmentProxyTarget, changeOrigin: true },
    },
  },
  build: {
    outDir: "dist",
    assetsDir: "assets",
    sourcemap: false,
    manifest: true,
    rollupOptions: {
      output: {
        manualChunks: {
          "vue-core": ["vue", "vue-router", "pinia"],
          "vue-query": ["@tanstack/vue-query"],
          "ui-vendor": ["reka-ui", "lucide-vue-next", "@vueuse/core"],
          validation: ["zod", "vee-validate", "@vee-validate/zod"],
        },
      },
    },
  },
});
