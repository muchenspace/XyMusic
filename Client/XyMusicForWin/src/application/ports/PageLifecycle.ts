export type PageHideListener = () => void | Promise<void>;

/** The desktop host waits for outstanding flushes before exiting. */
export interface PageLifecycle {
  onPageHide(listener: PageHideListener): () => void;
}
