import type { Track } from "../../domain/music";

export function trackSubtitle(track: Pick<Track, "title" | "artist" | "album">, showAlbum = false): string {
  const artist = track.artist.trim() || "未知歌手";
  const album = track.album.trim();
  if (!showAlbum || !album || album === "未知专辑" || album === track.title.trim() || album === artist) return artist;
  return `${artist} · ${album}`;
}
