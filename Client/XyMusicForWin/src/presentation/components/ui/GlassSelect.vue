<script setup lang="ts" generic="T extends string | number | boolean">
import { computed, ref, useId, watch } from "vue";
import { Check, ChevronDown } from "@lucide/vue";

const props = defineProps<{
  label: string;
  modelValue: T;
  options: readonly { value: T; label: string; hint?: string }[];
}>();
const emit = defineEmits<{ "update:modelValue": [value: T] }>();

const id = useId();
const trigger = ref<HTMLButtonElement>();
const list = ref<HTMLElement>();
const open = ref(false);
const active = ref(0);
const selected = computed(() => props.options.findIndex(option => option.value === props.modelValue));
const current = computed(() => props.options[selected.value]);

function show(index = Math.max(0, selected.value)) {
  active.value = index;
  open.value = true;
}

function close() {
  open.value = false;
}

function choose(index: number) {
  const option = props.options[index];
  close();
  if (option && option.value !== props.modelValue) emit("update:modelValue", option.value);
}

function onKeydown(event: KeyboardEvent) {
  if (event.isComposing || event.ctrlKey || event.metaKey) return;
  const last = props.options.length - 1;
  switch (event.key) {
    case "ArrowDown":
    case "ArrowUp":
      if (!open.value) show();
      else active.value = Math.max(0, Math.min(last, active.value + (event.key === "ArrowDown" ? 1 : -1)));
      break;
    case "Home":
    case "End":
      show(event.key === "Home" ? 0 : last);
      break;
    case "Enter":
    case " ":
      if (!event.repeat) open.value ? choose(active.value) : show();
      break;
    case "Escape":
      if (!open.value) return;
      close();
      break;
    default:
      return;
  }
  event.preventDefault();
  event.stopPropagation();
}

// The menu lives outside the scrolling page and its player-bar mask.
function placeMenu(button: HTMLElement, menu: HTMLElement) {
  const rect = button.getBoundingClientRect();
  const margin = 8;
  const gap = 6;
  const width = Math.min(Math.max(rect.width, 116), window.innerWidth - margin * 2);
  menu.style.width = `${width}px`;
  menu.style.left = `${Math.max(margin, Math.min(rect.left, window.innerWidth - margin - width))}px`;

  const page = button.closest("main");
  const clearance = page ? parseFloat(getComputedStyle(page).scrollPaddingBottom) || 0 : 0;
  const above = rect.top - gap - (page?.getBoundingClientRect().top ?? 0) - margin;
  const below = window.innerHeight - rect.bottom - gap - margin - clearance;
  const upwards = menu.offsetHeight > below && above > below;
  menu.classList.toggle("opens-up", upwards);
  menu.style.maxHeight = `${Math.max(0, upwards ? above : below)}px`;
  if (upwards) menu.style.bottom = `${window.innerHeight - rect.top + gap}px`;
  else menu.style.top = `${rect.bottom + gap}px`;
}

function revealActive() {
  const menu = list.value;
  if (menu && menu.scrollHeight > menu.clientHeight) {
    menu.children[active.value]?.scrollIntoView({ block: "nearest" });
  }
}

watch(active, revealActive, { flush: "post" });
watch(open, (visible, _, onCleanup) => {
  if (!visible || !trigger.value || !list.value) return;
  placeMenu(trigger.value, list.value);
  revealActive();

  const controller = new AbortController();
  const { signal } = controller;
  window.addEventListener("resize", close, { signal });
  window.addEventListener("blur", close, { signal });
  window.addEventListener("scroll", event => {
    if (event.target !== list.value) close();
  }, { capture: true, signal });
  onCleanup(() => controller.abort());
}, { flush: "post" });
</script>

<template>
  <div class="field-group glass-select">
    <span :id="`${id}-label`"><label :for="id">{{ label }}</label></span>
    <button
      :id="id"
      ref="trigger"
      type="button"
      class="glass-select-trigger"
      role="combobox"
      aria-haspopup="listbox"
      :aria-labelledby="`${id}-label`"
      :aria-expanded="open"
      :aria-controls="open ? `${id}-list` : undefined"
      :aria-activedescendant="open ? `${id}-option-${active}` : undefined"
      @click="open ? close() : show()"
      @keydown="onKeydown"
      @blur="close"
    >
      <span class="glass-select-copy">
        <span>{{ current?.label }}</span>
        <small v-if="current?.hint">{{ current.hint }}</small>
      </span>
      <ChevronDown :size="16" aria-hidden="true" />
    </button>

    <Teleport to="body">
      <Transition name="glass-menu" @before-leave="$event.setAttribute('inert', '')">
        <div
          v-if="open"
          :id="`${id}-list`"
          ref="list"
          class="glass-select-list"
          role="listbox"
          :aria-labelledby="`${id}-label`"
          @mousedown.prevent
        >
          <div
            v-for="(option, index) in options"
            :id="`${id}-option-${index}`"
            :key="index"
            role="option"
            class="glass-select-option"
            :class="{ active: index === active }"
            :aria-selected="index === selected"
            @pointermove="active = index"
            @click="choose(index)"
          >
            <span class="glass-select-copy">
              <span>{{ option.label }}</span>
              <small v-if="option.hint">{{ option.hint }}</small>
            </span>
            <Check v-if="index === selected" :size="16" :stroke-width="2.5" aria-hidden="true" />
          </div>
        </div>
      </Transition>
    </Teleport>
  </div>
</template>

<style scoped>
.glass-select { min-width: 0; }
.glass-select-trigger, .glass-select-option {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 16px;
  align-items: center;
  gap: 8px;
  min-width: 0;
  text-align: left;
  cursor: pointer;
  color: var(--text);
  font-size: 14px;
  font-weight: 500;
  line-height: 1.4;
}
.glass-select-trigger {
  width: 100%;
  min-height: 42px;
  padding: 5px 12px;
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--glass-field);
  box-shadow: inset 0 1px 2px var(--glass-shade), 0 1px 0 var(--glass-edge);
  transition: background-color var(--motion-fast), border-color var(--motion-fast), box-shadow var(--motion-base);
}
.glass-select-trigger:hover, .glass-select-trigger[aria-expanded="true"] {
  border-color: var(--line-strong);
  background: var(--glass-control);
}
.glass-select-trigger[aria-expanded="true"] { box-shadow: var(--control-shadow); }
.glass-select-trigger svg {
  color: var(--text-muted);
  transition: transform var(--motion-base) var(--ease-glide), color var(--motion-fast);
}
.glass-select-trigger[aria-expanded="true"] svg { transform: rotate(180deg); color: var(--text); }
.glass-select-copy { display: flex; flex-wrap: wrap; align-items: baseline; gap: 1px 8px; }
.glass-select-copy small { color: var(--text-muted); font-size: 12px; font-weight: 400; }
.glass-select-list {
  position: fixed;
  z-index: 230;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: 5px;
  border: 1px solid var(--glass-edge);
  border-radius: var(--radius-lg);
  background: linear-gradient(145deg, var(--glass-control), transparent 64%), var(--glass-panel);
  backdrop-filter: blur(24px) saturate(155%);
  box-shadow: inset 0 1px 0 var(--glass-highlight), var(--shadow-md), var(--shadow-lg);
  transform-origin: center top;
  --menu-offset: -5px;
}
.glass-select-list.opens-up { transform-origin: center bottom; --menu-offset: 5px; }
.glass-select-option {
  min-height: 36px;
  padding: 6px 9px;
  border-radius: var(--radius-sm);
  transition: background-color 110ms var(--ease-standard);
}
.glass-select-option + .glass-select-option { margin-top: 2px; }
.glass-select-option[aria-selected="true"] { color: var(--glass-contrast); font-weight: 650; }
.glass-select-option svg { color: var(--navigation-blue); }
.glass-select-option.active { background: var(--glass-selection); }
.glass-menu-enter-active { transition: opacity var(--motion-fast), transform var(--motion-base) var(--ease-glide); }
.glass-menu-leave-active { pointer-events: none; transition: opacity 120ms, transform 140ms var(--ease-standard); }
.glass-menu-enter-from, .glass-menu-leave-to { opacity: 0; transform: translateY(var(--menu-offset)) scale(.985, .96); }
@media (prefers-reduced-transparency: reduce), (forced-colors: active) {
  .glass-select-list { backdrop-filter: none; background: var(--surface-solid); }
}
@media (forced-colors: active) {
  .glass-select-option.active { outline: 2px solid Highlight; outline-offset: -2px; }
}
</style>
