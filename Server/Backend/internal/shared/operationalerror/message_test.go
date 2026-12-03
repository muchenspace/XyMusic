package operationalerror

import "testing"

func TestFormatMapsPathAndScanCodes(t *testing.T) {
	tests := []struct {
		name    string
		message string
		code    string
		want    string
	}{
		{
			name:    "source path changed",
			message: "Rescan the music source",
			code:    "SOURCE_PATH_CHANGED",
			want:    "源文件相对路径已变化或尚未完成路径核对，请重新扫描后再试。",
		},
		{
			name:    "source path unverified",
			message: "Rescan required",
			code:    "SOURCE_PATH_UNVERIFIED",
			want:    "源文件路径尚未完成核对，请重新扫描后再试。",
		},
		{
			name:    "unsafe source path",
			message: "Escaped managed root",
			code:    "UNSAFE_SOURCE_PATH",
			want:    "源文件路径超出托管目录安全范围，请重新扫描或检查文件位置后再试。",
		},
		{
			name:    "scan root unavailable",
			message: "stat failed",
			code:    "LIBRARY_SCAN_ROOT_UNAVAILABLE",
			want:    "扫描期间无法访问音源，或音源目录已变更。请检查挂载和访问权限后重试。",
		},
		{
			name:    "redacts host file paths inside chinese error",
			message: `源文件 D:\music\secret.flac 核对失败`,
			want:    DefaultFailureMessage,
		},
		{
			name:    "preserves non-sensitive chinese operational message",
			message: "源文件 \"artist/song.flac\" 路径核对失败：存在多个重名候选文件",
			want:    `源文件 "artist/song.flac" 路径核对失败：存在多个重名候选文件`,
		},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			message := test.message
			var code *string
			if test.code != "" {
				value := test.code
				code = &value
			}
			got := Format(&message, code)
			if got == nil || *got != test.want {
				t.Fatalf("Format() = %v, want %q", got, test.want)
			}
		})
	}
}

func TestFormatByCodeHidesUnknownRawDetails(t *testing.T) {
	message := "ffmpeg exited with status 1"
	code := "SOURCE_PATH_CHANGED"
	if got := FormatByCode(&message, &code); got == nil || *got != knownCodes[code] {
		t.Fatalf("FormatByCode() = %v, want %q", got, knownCodes[code])
	}
	rawHan := "内部自定义未分类中文报错"
	if got := FormatByCode(&rawHan, nil); got == nil || *got != DefaultFailureMessage {
		t.Fatalf("FormatByCode() = %v, want fallback", got)
	}
}
