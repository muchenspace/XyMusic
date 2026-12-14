import { vi } from "vitest";

const backingStores = new WeakMap<object, Map<string, string>>();

function storeFor(instance: object): Map<string, string> {
  let store = backingStores.get(instance);
  if (!store) {
    store = new Map<string, string>();
    backingStores.set(instance, store);
  }
  return store;
}

function isUsableStorage(candidate: unknown): candidate is Storage {
  if (!candidate || typeof candidate !== "object") return false;
  const storage = candidate as Partial<Storage>;
  return typeof storage.getItem === "function"
    && typeof storage.setItem === "function"
    && typeof storage.removeItem === "function"
    && typeof storage.clear === "function";
}

function installPrototypeMemoryStorage(): (name: "localStorage" | "sessionStorage") => Storage {
  const proto = typeof Storage !== "undefined" ? Storage.prototype : Object.prototype;
  if (typeof Storage !== "undefined") {
    Object.defineProperties(Storage.prototype, {
      length: { get() { return storeFor(this as object).size; }, configurable: true },
      clear: { value() { storeFor(this as object).clear(); }, writable: true, configurable: true },
      getItem: { value(key: string) { return storeFor(this as object).get(String(key)) ?? null; }, writable: true, configurable: true },
      key: { value(index: number) { return [...storeFor(this as object).keys()][index] ?? null; }, writable: true, configurable: true },
      removeItem: { value(key: string) { storeFor(this as object).delete(String(key)); }, writable: true, configurable: true },
      setItem: { value(key: string, value: string) { storeFor(this as object).set(String(key), String(value)); }, writable: true, configurable: true },
    });
  }
  return () => {
    const instance = Object.create(proto) as Storage;
    backingStores.set(instance, new Map<string, string>());
    if (typeof Storage === "undefined") {
      Object.defineProperties(instance, {
        length: { get() { return storeFor(instance).size; }, configurable: true },
        clear: { value: () => storeFor(instance).clear(), writable: true, configurable: true },
        getItem: { value: (key: string) => storeFor(instance).get(String(key)) ?? null, writable: true, configurable: true },
        key: { value: (index: number) => [...storeFor(instance).keys()][index] ?? null, writable: true, configurable: true },
        removeItem: { value: (key: string) => storeFor(instance).delete(String(key)), writable: true, configurable: true },
        setItem: { value: (key: string, value: string) => storeFor(instance).set(String(key), String(value)), writable: true, configurable: true },
      });
    }
    return instance;
  };
}

let createFallbackStorage: ((name: "localStorage" | "sessionStorage") => Storage) | undefined;

function ensureWebStorage(name: "localStorage" | "sessionStorage"): void {
  const targetWindow = typeof window !== "undefined" ? window : undefined;
  let windowCandidate: unknown;
  try {
    windowCandidate = targetWindow?.[name];
  } catch {
    windowCandidate = undefined;
  }
  let usable: Storage;
  if (isUsableStorage(windowCandidate)) {
    usable = windowCandidate;
  } else {
    createFallbackStorage ??= installPrototypeMemoryStorage();
    usable = createFallbackStorage(name);
  }
  Object.defineProperty(globalThis, name, {
    configurable: true,
    enumerable: true,
    writable: true,
    value: usable,
  });
  if (targetWindow && (targetWindow as unknown) !== globalThis && !isUsableStorage(windowCandidate)) {
    Object.defineProperty(targetWindow, name, {
      configurable: true,
      enumerable: true,
      writable: true,
      value: usable,
    });
  }
}

ensureWebStorage("localStorage");
ensureWebStorage("sessionStorage");

// jsdom has no layout. Tests that exercise lens geometry deliver their own measurements.
Object.defineProperty(globalThis, "ResizeObserver", {
  configurable: true,
  writable: true,
  value: class {
    observe() {}
    unobserve() {}
    disconnect() {}
  },
});

Object.defineProperty(window, "matchMedia", {
  configurable: true,
  value: vi.fn().mockImplementation((query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
    addListener: vi.fn(),
    removeListener: vi.fn(),
    dispatchEvent: vi.fn(),
  })),
});
