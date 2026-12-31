import type { CancellationSignal } from "./Cancellation";
export interface AudioSnapshot {
  currentTime: number;
  duration: number;
  paused: boolean;
}

export interface AudioSourceMetadata {
  bitrate?: number;
  duration?: number;
}

export interface AudioPlayer {
  load(url: string, signal?: CancellationSignal, metadata?: AudioSourceMetadata): Promise<void>;
  preload?(url: string, signal?: CancellationSignal, metadata?: AudioSourceMetadata): Promise<void>;
  activatePreloaded?(fadeSeconds: number, onActivated?: () => void): Promise<boolean>;
  clearPreloaded?(): void;
  play(): Promise<void>;
  pause(): void;
  stop(): void;
  seek(seconds: number): void;
  setVolume(volume: number): void;
  snapshot(): AudioSnapshot;
  listeningTimeMs(): number;
  onUpdate(listener: (snapshot: AudioSnapshot) => void): () => void;
  onEnded(listener: () => void): () => void;
  onError(listener: (message: string) => void): () => void;
  onBuffering?(listener: () => void): () => void;
}
