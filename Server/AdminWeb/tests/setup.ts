function createMemoryStorage(): Storage {
  const store = new Map<string, string>();
  return {
    get length() {
      return store.size;
    },
    clear() {
      store.clear();
    },
    getItem(key: string) {
      return store.get(key) ?? null;
    },
    key(index: number) {
      return [...store.keys()][index] ?? null;
    },
    removeItem(key: string) {
      store.delete(key);
    },
    setItem(key: string, value: string) {
      store.set(key, String(value));
    },
  };
}

function ensureWebStorage(name: "localStorage" | "sessionStorage"): void {
  const target = typeof window !== "undefined" ? window : globalThis;
  let existing: Storage | undefined;
  try {
    existing = target[name];
  } catch {
    existing = undefined;
  }
  if (
    existing
    && typeof existing.getItem === "function"
    && typeof existing.setItem === "function"
    && typeof existing.removeItem === "function"
    && typeof existing.clear === "function"
  ) {
    return;
  }
  const polyfill = createMemoryStorage();
  Object.defineProperty(globalThis, name, {
    configurable: true,
    enumerable: true,
    writable: true,
    value: polyfill,
  });
  if (typeof window !== "undefined" && (window as unknown) !== globalThis) {
    Object.defineProperty(window, name, {
      configurable: true,
      enumerable: true,
      writable: true,
      value: polyfill,
    });
  }
}

ensureWebStorage("localStorage");
ensureWebStorage("sessionStorage");
