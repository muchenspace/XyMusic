const EDITABLE_INPUT_TYPES = new Set([
  "text",
  "search",
  "password",
  "url",
  "email",
  "tel",
  "number",
]);

export function installBrowserContextMenuGuard(
  target: Pick<EventTarget, "addEventListener" | "removeEventListener"> = window,
): () => void {
  let active = true;
  const listener: EventListener = (event) => {
    if (shouldSuppressBrowserContextMenu(event)) event.preventDefault();
  };
  target.addEventListener("contextmenu", listener, false);
  return () => {
    if (!active) return;
    active = false;
    target.removeEventListener("contextmenu", listener, false);
  };
}

export function shouldSuppressBrowserContextMenu(
  event: Pick<Event, "defaultPrevented" | "target">,
): boolean {
  if (event.defaultPrevented) return false;
  return !isEditableContextMenuTarget(event.target);
}

export function isEditableContextMenuTarget(target: EventTarget | null): boolean {
  const element = resolveEventElement(target);
  if (!element) return false;

  const textarea = element.closest("textarea");
  if (textarea) return !textarea.disabled;

  const input = element.closest("input");
  if (input) {
    if (input.disabled) return false;
    const type = (input.getAttribute("type") ?? input.type ?? "text").trim().toLowerCase() || "text";
    return EDITABLE_INPUT_TYPES.has(type);
  }

  return isContentEditableElement(element);
}

function resolveEventElement(target: EventTarget | null): HTMLElement | null {
  if (target instanceof HTMLElement) return target;
  if (target instanceof Node) return target.parentElement;
  return null;
}

function isContentEditableElement(element: HTMLElement): boolean {
  if (element.isContentEditable) return true;
  const host = element.closest<HTMLElement>("[contenteditable]");
  if (!host) return false;
  const value = host.getAttribute("contenteditable")?.trim().toLowerCase();
  return value === "" || value === "true" || value === "plaintext-only";
}
