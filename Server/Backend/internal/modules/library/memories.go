package library

import (
	"context"
	"errors"
	"strings"
	"time"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/mediadto"
	"xymusic/server/internal/shared/pagination"
	"xymusic/server/internal/shared/textlength"
)

type MemoriesStore interface {
	Journal(context.Context, JournalQuery) ([]JournalRecord, error)
	SaveNote(context.Context, string, string, NoteInput, string) (JournalRecord, error)
	DeleteNote(context.Context, string, string, int) error
	Memories(context.Context, MemoryWindow) (ListeningReport, error)
}

var ErrNoteConflict = errors.New("journal entry has changed")

type NoteInput struct {
	TrackID    string `json:"trackId"`
	Body       string `json:"body"`
	PositionMS *int64 `json:"positionMs"`
	Version    int    `json:"version"`
}
type JournalRecord struct {
	ID string `json:"id"`
	NoteInput
	TrackTitle string    `json:"trackTitle"`
	CreatedAt  time.Time `json:"createdAt"`
	UpdatedAt  time.Time `json:"updatedAt"`
}
type JournalEntry struct {
	JournalRecord
	Track *mediadto.TrackSummaryDTO `json:"track"`
}
type JournalPage struct {
	Items      []JournalEntry `json:"items"`
	NextCursor *string        `json:"nextCursor"`
}
type JournalCursor struct {
	CreatedAt time.Time
	ID        string
}
type JournalQuery struct {
	UserID, TrackID, Search string
	After                   *JournalCursor
	Limit                   int
}

func (s *Service) Journal(ctx context.Context, userID, trackID, search, cursor string, limit *int) (JournalPage, error) {
	search = strings.TrimSpace(search)
	if (trackID != "" && !ValidLibraryUUID(trackID)) || textlength.UTF16(search) > 100 || strings.ContainsRune(search, 0) {
		return JournalPage{}, apperror.Validation("无效的手账查询")
	}
	size, err := libraryPageLimit(limit)
	if err != nil {
		return JournalPage{}, err
	}
	scope := "journal:" + userID + ":" + trackID
	after, err := pagination.DecodeCursor[JournalCursor](s.cursors, scope, cursor)
	if err != nil {
		return JournalPage{}, err
	}
	rows, err := s.repository.Journal(ctx, JournalQuery{UserID: userID, TrackID: trackID, Search: search, After: after, Limit: size + 1})
	if err != nil {
		return JournalPage{}, err
	}
	rows, more := libraryPage(rows, size)
	ids := make([]string, 0, len(rows))
	for _, r := range rows {
		if r.TrackID != "" {
			ids = append(ids, r.TrackID)
		}
	}
	tracks, err := s.catalog.TrackSummaries(ctx, userID, ids)
	if err != nil {
		return JournalPage{}, err
	}
	byID := trackDTOsByID(tracks)
	page := JournalPage{Items: make([]JournalEntry, 0, len(rows))}
	for _, r := range rows {
		entry := JournalEntry{JournalRecord: r}
		if track, ok := byID[r.TrackID]; ok {
			entry.Track = &track
		}
		page.Items = append(page.Items, entry)
	}
	if more {
		last := rows[len(rows)-1]
		next, err := pagination.EncodeCursor(s.cursors, scope, JournalCursor{last.CreatedAt, last.ID})
		if err != nil {
			return JournalPage{}, err
		}
		page.NextCursor = &next
	}
	return page, nil
}

func noteError(err error) error {
	if errors.Is(err, ErrNoteConflict) {
		return apperror.Conflict(apperror.CodeVersionConflict, "手账已更新或已删除，请刷新后重试", nil)
	}
	return err
}

func (s *Service) SaveNote(ctx context.Context, userID, id string, in NoteInput) (JournalRecord, error) {
	in.Body = strings.TrimSpace(in.Body)
	if !ValidLibraryUUID(id) || in.Version < 0 || in.Version > 2147483646 || in.Body == "" || textlength.UTF16(in.Body) > 2000 || strings.ContainsRune(in.Body, 0) {
		return JournalRecord{}, apperror.Validation("手账正文请填写 1 至 2000 个字符")
	}
	if in.PositionMS != nil && (*in.PositionMS < 0 || *in.PositionMS > MaximumSafeJSONInteger) {
		return JournalRecord{}, apperror.Validation("无效的播放时间")
	}
	var title string
	if in.Version == 0 {
		if !ValidLibraryUUID(in.TrackID) {
			return JournalRecord{}, apperror.Validation("请选择一首歌")
		}
		track, err := s.requirePresentedTrack(ctx, userID, in.TrackID)
		if err != nil {
			return JournalRecord{}, err
		}
		if in.PositionMS != nil && track.DurationMS > 0 && *in.PositionMS > track.DurationMS {
			return JournalRecord{}, apperror.Validation("时间点超过歌曲长度")
		}
		title = track.Title
	}
	row, err := s.repository.SaveNote(ctx, userID, id, in, title)
	return row, noteError(err)
}

func (s *Service) DeleteNote(ctx context.Context, userID, id string, version int) error {
	if !ValidLibraryUUID(id) || version < 1 || version > 2147483647 {
		return apperror.Validation("手账版本无效")
	}
	return noteError(s.repository.DeleteNote(ctx, userID, id, version))
}

// A start alone records playback intent. Memories require one full second of
// listening in that session, independent of the playback position.
const MinimumMemoryListenedMS = int64(time.Second / time.Millisecond)

type MemoryWindow struct {
	UserID, Zone     string
	Day, Month, Year time.Time
}
type ListeningDay struct {
	Date       string `json:"date"`
	Plays      int64  `json:"plays"`
	ListenedMS int64  `json:"listenedMs"`
}
type Ranking[T any] struct {
	ID    string `json:"-"`
	Item  T      `json:"item"`
	Plays int64  `json:"plays"`
}
type MemoryTrack struct {
	TrackID    string                   `json:"-"`
	Track      mediadto.TrackSummaryDTO `json:"track"`
	Plays      int64                    `json:"plays"`
	At         *time.Time               `json:"at,omitempty"`
	ListenedMS int64                    `json:"listenedMs"`
}
type ListeningSummary struct {
	Plays      int64                                `json:"plays"`
	TrackCount int                                  `json:"trackCount"`
	ListenedMS int64                                `json:"listenedMs"`
	Tracks     []MemoryTrack                        `json:"tracks"`
	Artists    []Ranking[mediadto.ArtistSummaryDTO] `json:"artists"`
	Albums     []Ranking[mediadto.AlbumSummaryDTO]  `json:"albums"`
}
type ListeningReport struct {
	AllTime   ListeningSummary `json:"allTime"`
	Year      ListeningSummary `json:"year"`
	Month     ListeningSummary `json:"month"`
	Days      []ListeningDay   `json:"days"`
	Timeline  []MemoryTrack    `json:"timeline"`
	OnThisDay []MemoryTrack    `json:"onThisDay"`
}

func (s *Service) Memories(ctx context.Context, userID, date, zone string) (ListeningReport, error) {
	if zone == "" {
		zone = "Asia/Shanghai"
	}
	if len(zone) > 64 || zone == "Local" || strings.Contains(zone, "..") {
		return ListeningReport{}, apperror.Validation("无效的时区")
	}
	location, err := s.locateZone(zone)
	if err != nil {
		return ListeningReport{}, apperror.Validation("无效的时区")
	}
	if date == "" {
		date = s.clock.Now().In(location).Format(time.DateOnly)
	}
	day, err := time.ParseInLocation(time.DateOnly, date, location)
	if err != nil || day.Year() < 1970 || day.Year() > 9998 {
		return ListeningReport{}, apperror.Validation("无效的日期")
	}
	out, err := s.repository.Memories(ctx, MemoryWindow{
		UserID: userID, Zone: zone, Day: day,
		Month: time.Date(day.Year(), day.Month(), 1, 0, 0, 0, 0, location),
		Year:  time.Date(day.Year(), 1, 1, 0, 0, 0, 0, location),
	})
	if err != nil {
		return ListeningReport{}, err
	}
	groups := []*[]MemoryTrack{&out.AllTime.Tracks, &out.Year.Tracks, &out.Month.Tracks, &out.Timeline, &out.OnThisDay}
	var ids []string
	for _, group := range groups {
		for _, row := range *group {
			ids = append(ids, row.TrackID)
		}
	}
	tracks, err := s.catalog.TrackSummaries(ctx, userID, ids)
	if err != nil {
		return ListeningReport{}, err
	}
	byID := trackDTOsByID(tracks)
	for _, group := range groups {
		available := make([]MemoryTrack, 0, len(*group))
		for _, row := range *group {
			if track, ok := byID[row.TrackID]; ok {
				row.Track = track
				available = append(available, row)
			}
		}
		*group = available
	}
	if err := presentRankings(ctx, s.catalog.ArtistSummaries, &out.Month.Artists, &out.Year.Artists, &out.AllTime.Artists); err != nil {
		return ListeningReport{}, err
	}
	if err := presentRankings(ctx, s.catalog.AlbumSummaries, &out.Month.Albums, &out.Year.Albums, &out.AllTime.Albums); err != nil {
		return ListeningReport{}, err
	}
	return out, nil
}

func presentRankings[T any](
	ctx context.Context,
	resolve func(context.Context, []string) (map[string]T, error),
	groups ...*[]Ranking[T],
) error {
	var ids []string
	for _, group := range groups {
		for _, row := range *group {
			ids = append(ids, row.ID)
		}
	}
	items, err := resolve(ctx, ids)
	if err != nil {
		return err
	}
	for _, group := range groups {
		available := make([]Ranking[T], 0, len(*group))
		for _, row := range *group {
			if item, ok := items[row.ID]; ok {
				row.Item = item
				available = append(available, row)
			}
		}
		*group = available
	}
	return nil
}
