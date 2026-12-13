package pagination

import "xymusic/server/internal/shared/apperror"

const (
	// MaxPage is a transport-level guard for the page number itself. Cursor
	// pagination can continue through every matching record without an offset cap.
	MaxPage     = 1_000_000_000
	MaxPageSize = 1_000
)

type Page struct {
	Page     int
	PageSize int
}

// ParseCursor validates logical page dimensions used together with a keyset cursor.
func ParseCursor(page, pageSize, defaultPageSize int) (Page, error) {
	return ParsePage(page, pageSize, defaultPageSize)
}

// ParsePage validates logical page dimensions without calculating an OFFSET.
func ParsePage(page, pageSize, defaultPageSize int) (Page, error) {
	if page == 0 {
		page = 1
	}
	if pageSize == 0 {
		pageSize = defaultPageSize
	}
	if page < 1 || page > MaxPage || pageSize < 1 || pageSize > MaxPageSize {
		return Page{}, apperror.Validation("分页参数无效")
	}
	return Page{Page: page, PageSize: pageSize}, nil
}

// MaxPages returns the transport-level maximum page number.
func MaxPages(pageSize int) int {
	if pageSize <= 0 {
		return 0
	}
	return MaxPage
}

// CursorLimit returns the number of rows to request for a cursor page,
// including one look-ahead row so the caller can determine whether another
// page exists.
func CursorLimit(page, pageSize int) int {
	if page < 1 || pageSize < 1 {
		return 0
	}
	return pageSize + 1
}

// TotalPages returns the exact number of pages for total rows at pageSize.
func TotalPages(total, pageSize int) int {
	if total <= 0 || pageSize <= 0 {
		return 0
	}
	return (total-1)/pageSize + 1
}
