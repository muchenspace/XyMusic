export type FailureContext = "playback" | "track" | "notification" | "miniMode";

export type FailurePresenter = (cause: unknown, context: FailureContext) => string;
