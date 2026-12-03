function isWebStorage(value: unknown): value is Storage {
  if (!value || typeof value !== "object") return false;
  const candidate = value as Partial<Storage>;
  return typeof candidate.getItem === "function"
    && typeof candidate.setItem === "function"
    && typeof candidate.removeItem === "function";
}

function createEphemeralStorage(): Storage {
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

let fallbackLocalStorage: Storage | undefined;
let fallbackSessionStorage: Storage | undefined;

export function safeLocalStorage(): Storage {
  try {
    const candidate = typeof window !== "undefined" ? window.localStorage : globalThis.localStorage;
    if (isWebStorage(candidate)) return candidate;
  } catch {
    // Web Storage can be disabled or unavailable in restricted runtimes.
  }
  fallbackLocalStorage ??= createEphemeralStorage();
  return fallbackLocalStorage;
}

export function safeSessionStorage(): Storage {
  try {
    const candidate = typeof window !== "undefined" ? window.sessionStorage : globalThis.sessionStorage;
    if (isWebStorage(candidate)) return candidate;
  } catch {
    // Web Storage can be disabled or unavailable in restricted runtimes.
  }
  fallbackSessionStorage ??= createEphemeralStorage();
  return fallbackSessionStorage;
}
