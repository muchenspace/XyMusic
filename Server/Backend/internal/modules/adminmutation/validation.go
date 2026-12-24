package adminmutation

import "xymusic/server/internal/shared/apperror"

func InvalidMutation() error {
	return apperror.Validation("\u8bf7\u6c42\u53c2\u6570\u4e0d\u7b26\u5408\u63a5\u53e3\u8981\u6c42")
}
