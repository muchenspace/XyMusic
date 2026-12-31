import { createApp } from "vue";
import { createPinia, disposePinia } from "pinia";
import { installBrowserContextMenuGuard } from "./infrastructure/windows/browserContextMenuGuard";
import { applicationServicesKey } from "./presentation/services";

void bootstrap();

async function bootstrap(): Promise<void> {
  const releaseContextMenuGuard = installBrowserContextMenuGuard();
  try {
    if (new URLSearchParams(window.location.search).get("window") === "desktop-lyrics") {
      const { bootstrapDesktopLyricsWindow } = await import("./bootstrapDesktopLyricsWindow");
      const app = await bootstrapDesktopLyricsWindow("#app");
      app.onUnmount(releaseContextMenuGuard);
      return;
    }

    const [{ default: App }, { createApplicationServices }] = await Promise.all([
      import("./App.vue"),
      import("./bootstrap/services"),
      import("./styles/main.css"),
    ]);
    const app = createApp(App);
    const pinia = createPinia();
    const services = createApplicationServices();
    app.provide(applicationServicesKey, services);
    app.use(pinia);
    app.onUnmount(() => {
      releaseContextMenuGuard();
      disposePinia(pinia);
      services.queueLoading.cancel();
      services.playbackHandoff.detach();
      services.lyricsCache.clear();
      services.lyricsPreferencePersistence.dispose();
      services.artworkPalette.dispose();
      services.playbackSession.dispose();
      services.desktopLyricsController.dispose();
      services.desktopWindowController.dispose();
    });
    app.mount("#app");
  } catch (error) {
    releaseContextMenuGuard();
    throw error;
  }
}
