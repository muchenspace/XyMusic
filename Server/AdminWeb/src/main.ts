import { adminServices } from "@/app/bootstrap";
import { adminServicesKey } from "@/presentation/admin-services";
import { createPinia, disposePinia } from "pinia";
import { createApp } from "vue";
import App from "@/App.vue";
import { queryClient, vueQueryPluginOptions } from "@/app/query-client";
import { handleExternalAuthChange, router } from "@/app/router";
import { observeAdminAuthChange } from "@/api/auth-sync";
import "@/styles/main.css";
import { VueQueryPlugin } from "@tanstack/vue-query";

const stopAuthObserver = observeAdminAuthChange(handleExternalAuthChange);
const app = createApp(App);
app.provide(adminServicesKey, adminServices);
const pinia = createPinia();
app.use(pinia);
app.use(VueQueryPlugin, vueQueryPluginOptions);
app.use(router);
app.mount("#app");

app.onUnmount(() => {
  stopAuthObserver();
  disposePinia(pinia);
  queryClient.clear();
});

if (import.meta.hot) import.meta.hot.dispose(() => app.unmount());
