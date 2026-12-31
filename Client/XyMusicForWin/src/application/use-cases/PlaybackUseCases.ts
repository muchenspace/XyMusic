import type { CancellationSignal } from "../ports/Cancellation";
import type { PlaybackRepository } from "../ports/PlaybackRepository";

export class PlaybackUseCases {
  constructor(private readonly repository: PlaybackRepository) {}

  grant(trackId: string, signal?: CancellationSignal) {
    return this.repository.getPlaybackGrant(trackId, signal);
  }
  record(...args: Parameters<PlaybackRepository["recordPlayback"]>) {
    return this.repository.recordPlayback(...args);
  }
}
