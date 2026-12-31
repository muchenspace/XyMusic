<script setup lang="ts">
import { useAdminServices } from "@/presentation/admin-services";
import { artworkThumbnailUrl } from "@/shared/presentation/artwork-thumbnail";
import {
  Activity,
  Album,
  Camera,
  ChevronDown,
  FolderSync,
  LayoutDashboard,
  ListMusic,
  ListTodo,
  LogOut,
  Menu,
  Moon,
  Search,
  Settings,
  Sun,
  Users,
  X,
} from "lucide-vue-next";
import { useColorMode, useMediaQuery } from "@vueuse/core";
import { useQuery } from "@tanstack/vue-query";
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, ref, watch } from "vue";
import { loadRouteLocation, useRoute, useRouter } from "vue-router";
import { useAuthStore } from "@/stores/auth";
import { useUiStore } from "@/stores/ui";
import { appQueryKeys } from "@/presentation/query-keys";
import BaseDialog from "@/components/BaseDialog.vue";
import xymusicIcon from "@/assets/xymusic.png";

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const ui = useUiStore();
const { health } = useAdminServices();
const colorMode = useColorMode({ storageKey: "xymusic-theme", attribute: "class" });
const catalogOpen = ref(true);
const desktop = useMediaQuery("(min-width: 1024px)");
const drawerOpen = computed(() => !desktop.value && ui.sidebarOpen);
const drawer = ref<HTMLElement>();
const drawerTrigger = ref<HTMLButtonElement>();
const closeTrigger = ref<HTMLButtonElement>();
const quickSearch = ref("");
const avatarOpen = ref(false);
watch(desktop, () => { ui.sidebarOpen = false; });
watch(() => route.fullPath, () => { ui.sidebarOpen = false; });
watch(drawerOpen, async (open) => {
  await nextTick();
  if (open !== drawerOpen.value || desktop.value) return;
  (open ? closeTrigger.value : drawerTrigger.value)?.focus({ preventScroll: true });
});
onBeforeUnmount(() => { ui.sidebarOpen = false; });

function handleDrawerKey(event: KeyboardEvent): void {
  if (!drawerOpen.value || avatarOpen.value) return;
  if (event.key === "Escape") {
    event.preventDefault();
    ui.sidebarOpen = false;
    return;
  }
  if (event.key !== "Tab" || !drawer.value) return;
  const buttons = drawer.value.querySelectorAll<HTMLButtonElement>("button:not(:disabled)");
  const first = buttons[0];
  const last = buttons[buttons.length - 1];
  if (!first || !last) return;
  const edge = event.shiftKey ? first : last;
  if (document.activeElement !== edge) return;
  event.preventDefault();
  (event.shiftKey ? last : first).focus({ preventScroll: true });
}
const ArtworkUploadField = defineAsyncComponent(() => import("@/components/ArtworkUploadField.vue"));
const readiness = useQuery({
  queryKey: appQueryKeys.serviceReadiness,
  queryFn: ({ signal }) => health.execute(signal),
  refetchInterval: computed(() => route.name === "sources" ? 5_000 : 30_000),
  retry: false,
});
const serviceReady = computed(() => readiness.isSuccess.value && readiness.data.value?.status === "ready");
const serviceLabel = computed(() => readiness.isPending.value ? "检查服务状态" : serviceReady.value ? "服务已连接" : "服务不可用");

const navigation = [
  { label: "仪表盘", icon: LayoutDashboard, to: "/dashboard" },
  { label: "用户管理", icon: Users, to: "/users" },
] as const;
const catalog = [
  { label: "曲目", icon: ListMusic, to: "/music/tracks" },
  { label: "专辑", icon: Album, to: "/music/albums" },
  { label: "艺术家", icon: Activity, to: "/music/artists" },
] as const;
const operations = [
  { label: "音源与扫描", icon: FolderSync, to: "/sources" },
  { label: "后台任务", icon: ListTodo, to: "/jobs" },
  { label: "系统设置", icon: Settings, to: "/settings" },
] as const;
const preloadedRoutes = new Set<string>();

const initials = computed(() => (auth.profile?.displayName || auth.profile?.username || "A").slice(0, 2).toUpperCase());
async function avatarCompleted(): Promise<void> {
  await auth.ensureSession(true);
  ui.notify("success", "管理员头像已更新");
}
function active(path: string): boolean { return route.path === path || route.path.startsWith(`${path}/`); }
function preload(path: string): void {
  if (preloadedRoutes.has(path)) return;
  preloadedRoutes.add(path);
  void loadRouteLocation(router.resolve(path)).catch(() => { preloadedRoutes.delete(path); });
}
function navigate(path: string): void {
  ui.sidebarOpen = false;
  if (route.fullPath === path) return;
  preload(path);
  void router.push(path);
}
function search(): void {
  const value = quickSearch.value.trim();
  if (!value) return;
  void router.push({ path: "/music/tracks", query: { search: value } });
  quickSearch.value = "";
}
async function logout(): Promise<void> {
  try {
    await auth.logout();
  } catch (error) {
    ui.notify("warning", "服务端会话撤销失败", error instanceof Error ? error.message : undefined);
  } finally {
    await router.replace("/login");
  }
}
</script>

<template>
  <div class="min-h-dvh bg-[var(--bg)]">
    <Transition name="nav-backdrop">
      <div v-if="drawerOpen" class="fixed inset-0 z-30 bg-slate-950/40 lg:hidden" @click="ui.sidebarOpen = false" />
    </Transition>
    <aside
      id="admin-drawer"
      ref="drawer"
      class="admin-drawer fixed inset-y-0 left-0 z-40 flex w-[248px] flex-col border-r border-[var(--border)] bg-[var(--surface-solid)]"
      :class="{ 'is-open': drawerOpen }"
      :inert="!desktop && !drawerOpen"
      :role="drawerOpen ? 'dialog' : undefined"
      :aria-modal="drawerOpen || undefined"
      aria-label="管理导航"
      @keydown="handleDrawerKey"
    >
      <div class="flex h-14 items-center gap-3 border-b border-[var(--border)] px-4">
        <img :src="xymusicIcon" class="h-8 w-8 shrink-0 object-contain" alt="" width="32" height="32" aria-hidden="true" />
        <div>
          <p class="text-sm font-bold">XyMusic</p>
          <p class="text-[11px] text-[var(--muted)]">管理后台</p>
        </div>
        <button ref="closeTrigger" class="mobile-nav-control btn btn-ghost btn-icon ml-auto lg:hidden" type="button" aria-label="关闭导航" @click="ui.sidebarOpen = false"><X :size="18" /></button>
      </div>

      <nav class="min-h-0 flex-1 overflow-y-auto px-2 py-4" aria-label="主导航">
        <p class="mb-2 px-3 text-[11px] font-semibold text-[var(--muted)]">概览</p>
        <button v-for="item in navigation" :key="item.to" type="button" :aria-current="active(item.to) ? 'page' : undefined" class="nav-item mb-1 flex w-full items-center border-l-2 px-3 py-2 text-left text-sm font-medium"
          :class="active(item.to) ? 'nav-item-active border-[var(--primary)] bg-[var(--primary-soft)] text-[var(--primary)]' : 'border-transparent text-[var(--muted)] hover:bg-[var(--surface-muted)] hover:text-[var(--text)]'" @pointerenter="preload(item.to)" @focus="preload(item.to)" @click="navigate(item.to)">
          <span class="nav-item-content"><component :is="item.icon" :size="18" /><span>{{ item.label }}</span></span>
        </button>

        <button type="button" class="mb-1 mt-5 flex w-full items-center justify-between px-3 text-[11px] font-semibold text-[var(--muted)]" :aria-expanded="catalogOpen" aria-controls="catalog-links" @click="catalogOpen = !catalogOpen">
          <span>音乐资料库</span><ChevronDown :size="14" class="transition-transform" :class="catalogOpen ? '' : '-rotate-90'" />
        </button>
        <div id="catalog-links" class="nav-group" :class="{ expanded: catalogOpen }" :inert="!catalogOpen">
          <div class="nav-group-content">
            <button v-for="item in catalog" :key="item.to" type="button" :aria-current="active(item.to) ? 'page' : undefined" class="nav-item mb-1 flex w-full items-center border-l-2 px-3 py-2 text-left text-sm font-medium"
              :class="active(item.to) ? 'nav-item-active border-[var(--primary)] bg-[var(--primary-soft)] text-[var(--primary)]' : 'border-transparent text-[var(--muted)] hover:bg-[var(--surface-muted)] hover:text-[var(--text)]'" @pointerenter="preload(item.to)" @focus="preload(item.to)" @click="navigate(item.to)">
              <span class="nav-item-content"><component :is="item.icon" :size="18" /><span>{{ item.label }}</span></span>
            </button>
          </div>
        </div>

        <p class="mb-2 mt-5 px-3 text-[11px] font-semibold text-[var(--muted)]">系统</p>
        <button v-for="item in operations" :key="item.to" type="button" :aria-current="active(item.to) ? 'page' : undefined" class="nav-item mb-1 flex w-full items-center border-l-2 px-3 py-2 text-left text-sm font-medium"
          :class="active(item.to) ? 'nav-item-active border-[var(--primary)] bg-[var(--primary-soft)] text-[var(--primary)]' : 'border-transparent text-[var(--muted)] hover:bg-[var(--surface-muted)] hover:text-[var(--text)]'" @pointerenter="preload(item.to)" @focus="preload(item.to)" @click="navigate(item.to)">
          <span class="nav-item-content"><component :is="item.icon" :size="18" /><span>{{ item.label }}</span></span>
        </button>
      </nav>

      <div class="border-t border-[var(--border)] p-3">
        <div class="flex items-center gap-3 px-1 py-1">
          <button type="button" class="group relative grid h-8 w-8 shrink-0 place-items-center overflow-hidden rounded-full bg-[var(--surface-strong)] text-xs font-bold text-[var(--text)] ring-offset-2 ring-offset-[var(--surface-solid)] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--primary)]" aria-label="修改管理员头像" @click="avatarOpen = true">
            <img v-if="auth.profile?.avatar" :src="artworkThumbnailUrl(auth.profile.avatar.url, 128)" alt="管理员头像" class="h-full w-full object-cover" width="32" height="32" decoding="async" />
            <span v-else>{{ initials }}</span>
            <span class="absolute inset-0 grid place-items-center bg-slate-950/55 text-white opacity-0 transition-opacity group-hover:opacity-100 group-focus-visible:opacity-100"><Camera :size="13" /></span>
          </button>
          <div class="min-w-0 flex-1">
            <p class="truncate text-sm font-semibold">{{ auth.profile?.displayName }}</p>
            <p class="truncate text-xs text-[var(--muted)]">@{{ auth.profile?.username }}</p>
          </div>
          <button type="button" class="btn btn-ghost btn-icon" aria-label="退出登录" @click="logout"><LogOut :size="17" /></button>
        </div>
      </div>
    </aside>

    <div :inert="drawerOpen" class="flex h-dvh min-h-0 flex-col overflow-hidden lg:pl-[248px]">
      <header class="relative z-20 flex h-14 shrink-0 items-center gap-3 border-b border-[var(--border)] bg-[var(--surface-solid)] px-4 sm:px-6">
        <button ref="drawerTrigger" :aria-expanded="drawerOpen" aria-controls="admin-drawer" type="button" class="mobile-nav-control btn btn-secondary btn-icon lg:hidden" aria-label="打开导航" @click="ui.sidebarOpen = true"><Menu :size="18" /></button>
        <form class="relative hidden w-full max-w-md sm:block" role="search" @submit.prevent="search">
          <Search :size="17" class="pointer-events-none absolute left-3.5 top-1/2 -translate-y-1/2 text-[var(--muted)]" />
          <input v-model="quickSearch" class="ui-input !pl-10" type="search" placeholder="搜索曲目、专辑或艺术家" aria-label="全局搜索" />
          <kbd class="pointer-events-none absolute right-3 top-1/2 -translate-y-1/2 rounded border border-[var(--border)] px-1.5 py-0.5 text-[10px] text-[var(--muted)]">Enter</kbd>
        </form>
        <div class="ml-auto flex items-center gap-2">
          <button type="button" class="theme-toggle btn btn-secondary btn-icon" :aria-label="colorMode === 'dark' ? '切换到浅色' : '切换到深色'" @click="colorMode = colorMode === 'dark' ? 'light' : 'dark'">
            <span class="theme-icon-stage" aria-hidden="true">
              <Transition name="theme-icon">
                <Sun v-if="colorMode === 'dark'" key="sun" :size="17" />
                <Moon v-else key="moon" :size="17" />
              </Transition>
            </span>
          </button>
          <div class="hidden items-center gap-2 border border-[var(--border)] bg-[var(--surface-muted)] px-2.5 py-1.5 text-xs font-medium text-[var(--muted)] md:flex" :title="readiness.error.value instanceof Error ? readiness.error.value.message : undefined">
            <span class="h-1.5 w-1.5 rounded-full" :class="serviceReady ? 'bg-emerald-500' : readiness.isPending.value ? 'animate-pulse bg-amber-500' : 'bg-rose-500'" />{{ serviceLabel }}
          </div>
        </div>
        <Transition name="route-progress-fade">
          <span v-if="ui.routePending" class="route-progress" aria-hidden="true" />
        </Transition>
      </header>
      <main class="flex min-h-0 w-full flex-1 flex-col overflow-y-auto px-4 pt-5 sm:px-6 lg:px-8">
        <div class="relative pb-5" :class="route.meta.fillViewport ? 'flex min-h-0 flex-1 flex-col' : 'shrink-0'">
          <RouterView v-slot="{ Component, route: viewRoute }">
            <div
              :key="viewRoute.path"
              :data-route-path="viewRoute.path"
              class="bg-[var(--bg)]"
              :class="viewRoute.meta.fillViewport ? 'flex min-h-0 flex-1 flex-col' : ''"
            >
              <component :is="Component" />
            </div>
          </RouterView>
        </div>
      </main>
    </div>
    <BaseDialog v-model="avatarOpen" title="管理员头像" description="头像会显示在管理端侧栏，并同步到当前管理员账户。">
      <div v-if="auth.profile" class="flex flex-col items-center gap-4 py-3">
        <ArtworkUploadField v-if="avatarOpen" :target-id="auth.profile.id" purpose="USER_AVATAR" :image-url="auth.profile.avatar?.url" :alt="`${auth.profile.displayName}的头像`" noun="头像" shape="circle" @completed="avatarCompleted">
          <span class="text-3xl font-extrabold">{{ initials }}</span>
        </ArtworkUploadField>
        <p class="max-w-sm text-center text-xs leading-5 text-[var(--muted)]">支持 JPEG、PNG、WebP；上传完成后当前会话会立即刷新。</p>
      </div>
      <template #footer><button type="button" class="btn btn-secondary" @click="avatarOpen = false">关闭</button></template>
    </BaseDialog>
  </div>
</template>

<style scoped>
.nav-backdrop-enter-active,
.nav-backdrop-leave-active { transition: opacity var(--motion-base) ease; }
.nav-backdrop-enter-from,
.nav-backdrop-leave-to { opacity: 0; }
.admin-drawer {
  transform: translateX(-100%);
  transition: transform var(--motion-fast) var(--motion-ease-in);
}
.admin-drawer.is-open {
  transform: translateX(0);
  transition: transform var(--motion-slow) var(--motion-ease-out);
}
@media (min-width: 1024px) {
  .admin-drawer { transform: none; transition: none; }
}
/* The few links collapse with the row, so the system section never jumps. */
.nav-group {
  display: grid;
  grid-template-rows: 0fr;
  transition: grid-template-rows var(--motion-base) var(--motion-ease-out);
}
.nav-group.expanded { grid-template-rows: 1fr; }
.nav-group-content {
  min-height: 0;
  overflow: clip;
  opacity: 0;
  transform: translateY(-5px);
  transition: opacity var(--motion-fast) ease, transform var(--motion-base) var(--motion-ease-out);
}
.nav-group.expanded .nav-group-content { opacity: 1; transform: none; }
.nav-item:focus-visible { outline-offset: -2px; }
.nav-item {
  transition: background-color var(--motion-fast) ease, border-color var(--motion-fast) ease, color var(--motion-fast) ease;
}
.nav-item-content {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: .75rem;
  transition: transform var(--motion-base) var(--motion-ease-out);
}
.nav-item:hover .nav-item-content,
.nav-item:focus-visible .nav-item-content { transform: translateX(3px); }
.nav-item-active .nav-item-content { transform: translateX(2px); }
.nav-item-active:hover .nav-item-content,
.nav-item-active:focus-visible .nav-item-content { transform: translateX(3px); }
.nav-item:active .nav-item-content { transform: translateX(2px) scale(.985); }
.theme-toggle { overflow: hidden; }
.theme-icon-stage {
  position: relative;
  display: grid;
  width: 17px;
  height: 17px;
  place-items: center;
}
.theme-icon-stage :deep(svg) {
  position: absolute;
  inset: 0;
  transform-origin: center;
}
.theme-icon-enter-active,
.theme-icon-leave-active { transition: opacity var(--motion-fast) ease, transform var(--motion-base) var(--motion-ease-out); }
.theme-icon-enter-from { opacity: 0; transform: rotate(-90deg) scale(.55); }
.theme-icon-leave-to { opacity: 0; transform: rotate(90deg) scale(.55); }
@media (min-width: 1024px) {
  .mobile-nav-control { display: none !important; }
}
</style>
