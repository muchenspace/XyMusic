// Package operationalerror formats internal job, scan, and writeback errors into
// sanitized, user-facing localized messages without exposing host internals.
package operationalerror

import (
	"regexp"
	"strings"
	"unicode/utf8"
)

const DefaultFailureMessage = "任务执行失败，请稍后重试；如问题持续出现，请查看服务端日志。"

var knownMessages = map[string]string{
	"Cancelled by an administrator":                                   "任务已由管理员取消。",
	"Music source was disabled":                                       "音乐源已停用，任务已取消。",
	"The scan worker lease expired before completion":                 "扫描任务执行中断，请重试。",
	"The previous scan stopped before completion":                     "上一次扫描未完成，请重新扫描。",
	"The final worker lease expired before completion":                "任务执行中断，请重试。",
	"Media job lease expired after all retry attempts were used":      "媒体处理多次重试后仍未完成，请检查服务状态。",
	"Object cleanup lease expired after all retry attempts were used": "资源清理多次重试后仍未完成，请检查服务状态。",
	"A newer upload superseded this media job":                        "该任务已被较新的上传替代。",
	"A newer source generation superseded this media job":             "该任务已被较新的音乐源版本替代。",
}

var knownCodes = map[string]string{
	"MEDIA_UPLOAD_MISMATCH":                    "媒体文件校验失败，请检查文件格式后重试。",
	"DEPENDENCY_UNAVAILABLE":                   "相关处理服务暂时不可用，请检查服务配置后重试。",
	"SOURCE_SIZE_MISMATCH":                     "从对象存储读取的源音频不完整，尚未开始转码，请重试。",
	"SOURCE_CHECKSUM_MISMATCH":                 "从对象存储读取的源音频校验失败，尚未开始转码，请重试。",
	"WORKER_LEASE_EXPIRED":                     "任务执行中断，请重试。",
	"WRITEBACK_LEASE_LOST":                     "任务执行中断，请重试。",
	"WRITEBACK_INTERRUPTED":                    "任务执行中断，请重试。",
	"WRITEBACK_CANCELLED":                      "元数据回写任务已取消。",
	"SOURCE_CHANGED":                           "源文件已发生变化，请重新扫描后再试。",
	"SOURCE_PATH_CHANGED":                      "源文件相对路径已变化，请重新扫描后再试。",
	"UNSAFE_SOURCE_PATH":                       "源文件路径超出托管目录安全范围，请重新扫描或检查文件位置后再试。",
	"ROLLBACK_FAILED":                          "标签回写失败且自动回滚未完成，请检查源音频文件状态后再试。",
	"ARTWORK_WRITEBACK_UNSUPPORTED":            "当前音频容器暂不支持安全写入封面图片，请仅修改文本标签后重试。",
	"ARTWORK_FORMAT_UNSUPPORTED":               "封面图片格式不受支持，请更换图片后重试。",
	"METADATA_CHANGED":                         "曲目信息已发生变化，请刷新后重试。",
	"METADATA_NOT_FOUND":                       "曲目元数据不存在，请刷新后重试。",
	"LIBRARY_SCAN_FAILED":                      "音乐源扫描失败，请使用扫描 ID 查阅服务端日志。",
	"LIBRARY_SCAN_PARTIAL_FAILURE":             "部分文件扫描失败，请在「音源与扫描」的扫描记录中查看失败明细。",
	"LIBRARY_SCAN_ALL_FILES_FAILED":            "全部文件扫描失败，请在「音源与扫描」的扫描记录中查看失败明细。",
	"LIBRARY_SCAN_ROOT_UNAVAILABLE":            "扫描期间无法访问音源，或音源目录已变更。请检查挂载和访问权限后重试。",
	"LIBRARY_SCAN_ROOT_MISSING":                "音源目录不存在，请检查目录路径和挂载状态。",
	"LIBRARY_SCAN_ROOT_DENIED":                 "没有权限读取音源目录，请检查服务运行账号的访问权限。",
	"LIBRARY_SCAN_PATTERN_FAILED":              "无法解析扫描规则，请检查音源的包含和排除规则。",
	"LIBRARY_SCAN_DISCOVERY_FAILED":            "遍历音源目录失败，请检查目录权限和挂载状态。",
	"LIBRARY_SCAN_PREPARE_FAILED":              "加载曲库索引失败，请检查数据库连接。",
	"LIBRARY_SCAN_FLUSH_FAILED":                "保存已扫描文件状态失败，请检查数据库连接和响应时间。",
	"LIBRARY_SCAN_CLEANUP_FAILED":              "清理缺失文件记录失败，请检查数据库状态。",
	"LIBRARY_SCAN_PROGRESS_FAILED":             "保存扫描进度和失败明细时出错，请检查数据库状态。",
	"LIBRARY_SCAN_CONTROL_FAILED":              "无法读取扫描任务状态，请检查数据库连接。",
	"EMPTY_SCAN_CLEANUP_REQUIRES_CONFIRMATION": "此次未发现音频，已保留原有曲目。请检查音源挂载和扫描规则，确实清空后再确认清理。",
}

var sensitivePatterns = []*regexp.Regexp{
	regexp.MustCompile(`(?i)(?:[a-z]:[\\/]|/(?:home|root|tmp|var|etc|usr|opt|srv)/)`),
	regexp.MustCompile(`(?i)(?:postgres(?:ql)?|mysql|mongodb(?:\+srv)?|redis|s3)://`),
	regexp.MustCompile(`(?i)\bBearer\s+`),
	regexp.MustCompile(`\beyJ[A-Za-z0-9_-]+\.`),
	regexp.MustCompile(`(?i)\b(?:password|secret|token|access[_-]?key|authorization)\b\s*[:=]`),
	regexp.MustCompile(`(?i)\b(?:select|insert|update|delete|alter|drop|create)\b.+\b(?:from|into|table|where)\b`),
	regexp.MustCompile(`\b(?:EACCES|EEXIST|EINVAL|EIO|ENOENT|ENOTDIR|EPERM|ETIMEDOUT|ECONNREFUSED|ECONNRESET|SQLSTATE)\b`),
}

// Format translates known internal messages/codes to safe user-facing text,
// passing through non-sensitive localized CJK operational messages when present.
func Format(message, code *string) *string {
	return format(message, code, true)
}

// FormatByCode translates only known error codes and falls back to the generic
// failure message for unknown internal details.
func FormatByCode(message, code *string) *string {
	return format(message, code, false)
}

func format(message, code *string, allowSafeHan bool) *string {
	if message == nil || strings.TrimSpace(*message) == "" {
		return nil
	}
	normalized := strings.TrimSpace(*message)
	if translated, exists := knownMessages[normalized]; exists {
		return &translated
	}
	if code != nil {
		if translated, exists := knownCodes[*code]; exists {
			return &translated
		}
	}
	if allowSafeHan && containsHan(normalized) && !containsSensitiveDetail(normalized) {
		value := strings.Join(strings.Fields(normalized), " ")
		value = truncateRunes(value, 1_000)
		return &value
	}
	value := DefaultFailureMessage
	return &value
}

func containsHan(value string) bool {
	for _, character := range value {
		if character >= '\u3400' && character <= '\u9fff' {
			return true
		}
	}
	return false
}

func containsSensitiveDetail(value string) bool {
	for _, pattern := range sensitivePatterns {
		if pattern.MatchString(value) {
			return true
		}
	}
	return false
}

func truncateRunes(value string, maximum int) string {
	if utf8.RuneCountInString(value) <= maximum {
		return value
	}
	return string([]rune(value)[:maximum])
}
