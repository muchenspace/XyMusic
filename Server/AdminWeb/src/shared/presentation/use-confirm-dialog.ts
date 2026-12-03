import { onBeforeUnmount, ref } from "vue";

export interface ConfirmDialogOptions {
  title: string;
  message: string;
  confirmLabel?: string;
  cancelLabel?: string;
  variant?: "primary" | "danger";
}

/** Coordinates an asynchronous in-app confirmation modal without blocking window.confirm. */
export function useConfirmDialog() {
  const open = ref(false);
  const options = ref<ConfirmDialogOptions>({ title: "", message: "" });
  let pendingResolve: ((confirmed: boolean) => void) | undefined;

  function resolvePending(confirmed: boolean): void {
    const resolve = pendingResolve;
    pendingResolve = undefined;
    open.value = false;
    resolve?.(confirmed);
  }

  function requestConfirm(nextOptions: ConfirmDialogOptions): Promise<boolean> {
    resolvePending(false);
    options.value = nextOptions;
    open.value = true;
    return new Promise<boolean>((resolve) => {
      pendingResolve = resolve;
    });
  }

  onBeforeUnmount(() => resolvePending(false));

  return {
    open,
    options,
    requestConfirm,
    confirm: () => resolvePending(true),
    cancel: () => resolvePending(false),
    setOpen: (value: boolean) => {
      if (!value) resolvePending(false);
    },
  };
}
