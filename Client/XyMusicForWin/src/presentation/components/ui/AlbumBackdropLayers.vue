<script setup lang="ts">
import { inject, onBeforeUnmount, ref, watch } from "vue";
import { playbackFlowKey } from "../../composables/usePlaybackBackdrop";

interface BackdropLayer {
  readonly id: number;
  readonly style: Record<string, string>;
}

const props = withDefaults(defineProps<{
  backdropStyle?: Record<string, string>;
  drift?: "running" | "paused";
  instant?: boolean;
}>(), {
  instant: false,
});

const ENTER_FALLBACK_MS = 560;
const EXIT_FALLBACK_MS = 440;

const attachFlow = inject(playbackFlowKey, null);
const flowCanvas = ref<HTMLCanvasElement | null>(null);
watch(flowCanvas, (canvas, _, cleanup) => {
  if (canvas && attachFlow) cleanup(attachFlow(canvas));
}, { flush: "post" });

let nextLayerId = 0;
let settleTimer = 0;

function normalizeStyle(style: Record<string, string> | undefined): Record<string, string> | null {
  if (!style) return null;
  return Object.keys(style).length > 0 ? { ...style } : null;
}

function styleSignature(style: Record<string, string> | null): string {
  if (!style) return "";
  return Object.keys(style).sort().map((key) => `${key}:${style[key]}`).join(";");
}

function prefersInstantTransition(): boolean {
  return Boolean(
    props.instant
    || document.hidden
    || window.matchMedia?.("(prefers-reduced-motion: reduce)").matches,
  );
}

function clearSettleTimer(): void {
  if (settleTimer !== 0) window.clearTimeout(settleTimer);
  settleTimer = 0;
}

const initialStyle = normalizeStyle(props.backdropStyle);
let currentSignature = styleSignature(initialStyle);
const outgoing = ref<BackdropLayer | null>(null);
const current = ref<BackdropLayer | null>(initialStyle ? { id: ++nextLayerId, style: initialStyle } : null);
const entering = ref(false);
const exiting = ref(false);

function settleTransition(event?: TransitionEvent): void {
  if (event?.propertyName && event.propertyName !== "opacity") return;
  clearSettleTimer();
  outgoing.value = null;
  entering.value = false;
  exiting.value = false;
}

function scheduleSettle(delayMs: number): void {
  clearSettleTimer();
  settleTimer = window.setTimeout(() => {
    settleTimer = 0;
    settleTransition();
  }, delayMs);
}

watch(() => props.instant, (instant) => {
  if (instant && (outgoing.value || entering.value || exiting.value)) {
    settleTransition();
  }
});

watch(() => props.backdropStyle, (style) => {
  const nextStyle = normalizeStyle(style);
  const nextSignature = styleSignature(nextStyle);
  if (nextSignature === currentSignature) return;
  currentSignature = nextSignature;
  clearSettleTimer();

  // Dynamic GPU mode crossfades colors directly inside the shared shader on one persistent canvas.
  if (props.drift && nextStyle && current.value) {
    outgoing.value = null;
    entering.value = false;
    exiting.value = false;
    current.value = { id: current.value.id, style: nextStyle };
    return;
  }

  if (prefersInstantTransition()) {
    outgoing.value = null;
    current.value = nextStyle ? { id: ++nextLayerId, style: nextStyle } : null;
    entering.value = false;
    exiting.value = false;
    return;
  }

  if (nextStyle) {
    if (!outgoing.value && current.value) {
      outgoing.value = current.value;
    }
    exiting.value = false;
    current.value = { id: ++nextLayerId, style: nextStyle };
    entering.value = true;
    scheduleSettle(ENTER_FALLBACK_MS);
    return;
  }

  if (current.value) {
    outgoing.value = current.value;
    current.value = null;
    entering.value = false;
    exiting.value = true;
    scheduleSettle(EXIT_FALLBACK_MS);
    return;
  }

  if (outgoing.value) {
    entering.value = false;
    exiting.value = true;
    scheduleSettle(EXIT_FALLBACK_MS);
  }
});

onBeforeUnmount(clearSettleTimer);
</script>

<template>
  <div v-if="outgoing || current" class="album-backdrop-layers" aria-hidden="true">
    <span
      v-if="outgoing"
      :key="outgoing.id"
      class="album-backdrop-layer"
      :class="{ 'is-exiting': exiting }"
      :style="outgoing.style"
      @transitionend.self="exiting && settleTransition($event)"
      @transitioncancel.self="exiting && settleTransition($event)"
    ></span>
    <span
      v-if="current"
      :key="current.id"
      class="album-backdrop-layer"
      :data-drift="drift"
      :class="{ 'is-entering': entering }"
      :style="current.style"
      @transitionend.self="entering && settleTransition($event)"
      @transitioncancel.self="entering && settleTransition($event)"
    >
      <canvas v-if="drift" ref="flowCanvas" class="album-flow"></canvas>
    </span>
  </div>
</template>
