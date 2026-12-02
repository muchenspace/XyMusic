export class NoScrapingNeededError extends Error {
  constructor() {
    super("所选曲目均已包含指定字段，无需刮削");
    this.name = "NoScrapingNeededError";
  }
}
