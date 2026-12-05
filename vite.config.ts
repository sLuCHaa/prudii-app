import { defineConfig } from "vitest/config";
import type { UserConfig } from "vite";
import react from "@vitejs/plugin-react";
import tailwindcss from "@tailwindcss/vite";

const host = process.env.TAURI_DEV_HOST;

export default defineConfig(async (): Promise<UserConfig> => ({
  plugins: [react(), tailwindcss()],
  test: {
    environment: "jsdom",
    include: ["src/**/*.test.{ts,tsx}"],
    setupFiles: ["src/test/setup.ts"],
  },
  clearScreen: false,
  build: {
    rollupOptions: {
      output: {
        codeSplitting: {
          groups: [
            {
              name: "editor",
              test: /node_modules[\\/]@tiptap[\\/]/,
              priority: 30,
              minSize: 1,
            },
            {
              name: "motion",
              test: /node_modules[\\/](motion|gsap)[\\/]/,
              priority: 20,
              minSize: 1,
            },
            {
              // Phosphor liefert pro Icon alle sechs Gewichte mit; eigener
              // Chunk, damit das nicht in einem App-Chunk untergeht.
              name: "icons",
              test: /node_modules[\\/]@phosphor-icons[\\/]/,
              priority: 15,
              minSize: 1,
            },
            {
              name: "vendor",
              test: /node_modules[\\/](react|react-dom|@tanstack[\\/]react-query|i18next|react-i18next)[\\/]/,
              priority: 10,
              minSize: 1,
            },
          ],
        },
      },
    },
  },
  server: {
    port: 1420,
    strictPort: true,
    host: host || false,
    hmr: host
      ? {
          protocol: "ws",
          host,
          port: 1421,
        }
      : undefined,
    watch: {
      ignored: ["**/src-tauri/**"],
    },
  },
}));
