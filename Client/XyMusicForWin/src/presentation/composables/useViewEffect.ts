import { onActivated, onBeforeUnmount, onDeactivated, onMounted } from "vue";

/** KeepAlive also activates a freshly mounted component. Own each resource once. */
export function useViewEffect(start: () => () => void): void {
  let release: (() => void) | undefined;
  const activate = () => { release ??= start(); };
  const deactivate = () => {
    release?.();
    release = undefined;
  };
  onMounted(activate);
  onActivated(activate);
  onDeactivated(deactivate);
  onBeforeUnmount(deactivate);
}
