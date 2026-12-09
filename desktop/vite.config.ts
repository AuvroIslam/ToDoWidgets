import { resolve } from "node:path";
import { defineConfig } from "vite";

// Two pages: the hub (index.html — the tray window, and the only one that talks to the cloud)
// and the widget view (widget.html — one window per list on the desktop, deliberately tiny).
export default defineConfig({
  clearScreen: false,
  server: { port: 1420, strictPort: true },
  build: {
    target: "es2022",
    rollupOptions: {
      input: {
        main: resolve(import.meta.dirname, "index.html"),
        widget: resolve(import.meta.dirname, "widget.html"),
      },
    },
  },
});
