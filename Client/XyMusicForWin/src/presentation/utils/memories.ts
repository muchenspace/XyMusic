import { formatDurationSeconds } from "../../shared/formatTime";

export function durationLabel(ms: number, includeSeconds = false): string {
  if (ms > 0 && ms < 1000) return "不足 1 秒";
  if (ms < 60_000) return `${Math.floor(ms / 1000)} 秒`;
  const minutes = Math.floor(ms / 60_000);
  const seconds = Math.floor(ms / 1000) % 60;
  if (includeSeconds && seconds) {
    const hours = minutes >= 60 ? `${Math.floor(minutes / 60)} 小时 ` : "";
    return `${hours}${minutes % 60} 分 ${seconds} 秒`;
  }
  return minutes < 60 ? `${minutes} 分钟` : `${Math.floor(minutes / 60)} 小时 ${minutes % 60} 分`;
}

export function timestamp(ms: number): string {
  return formatDurationSeconds(Math.floor(ms / 1000));
}

export function localDate(date: Date): string {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`;
}

export function calendarMonth(date: string) {
  const [year, month] = date.split("-").map(Number);
  const days = new Date(year, month, 0).getDate();
  const offset = (new Date(year, month - 1, 1).getDay() + 6) % 7;
  return Array.from({ length: days }, (_, index) => ({
    date: localDate(new Date(year, month - 1, index + 1)), day: index + 1, column: index === 0 ? offset + 1 : undefined,
  }));
}
