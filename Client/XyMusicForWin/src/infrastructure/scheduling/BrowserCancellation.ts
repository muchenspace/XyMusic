import type { CancellationFactory, CancellationToken } from "../../application/ports/Cancellation";

export const createCancellation: CancellationFactory = () => new BrowserCancellation();

class BrowserCancellation implements CancellationToken {
  private readonly controller = new AbortController();

  get signal(): AbortSignal {
    return this.controller.signal;
  }

  get aborted(): boolean {
    return this.controller.signal.aborted;
  }

  abort(reason?: unknown): void {
    if (!this.controller.signal.aborted) this.controller.abort(reason);
  }

  onAbort(listener: () => void): () => void {
    if (this.controller.signal.aborted) {
      listener();
      return () => undefined;
    }
    this.controller.signal.addEventListener("abort", listener, { once: true });
    return () => this.controller.signal.removeEventListener("abort", listener);
  }
}
