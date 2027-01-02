package adminsources

import (
	"strings"
	"testing"
	"time"

	"xymusic/server/internal/shared/libraryroot"
)

func TestScanTaskPresentationUsesOnlyClassifiedMessages(t *testing.T) {
	raw := "敏感信息 /mnt/audio/file.wav 密码 postgres://admin:secret@host"
	for _, tc := range []struct {
		code string
		hint string
	}{
		{ScanRootMissingCode, "目录不存在"},
		{ScanRootDeniedCode, "权限"},
		{ScanDiscoveryFailedCode, "遍历"},
		{ScanPrepareFailedCode, "曲库索引"},
		{ScanProgressFailedCode, "失败明细"},
		{ScanControlFailedCode, "任务状态"},
		{ScanPatternFailedCode, "规则"},
		{ScanCleanupFailedCode, "清理"},
		{ScanFlushFailedCode, "文件状态"},
		{ScanEmptyCleanupRequiredCode, "已保留原有曲目"},
		{ScanAllFilesFailedCode, "全部文件"},
		{ScanPartialFailureCode, "部分文件"},
		{scanFailedCode, "扫描 ID"},
	} {
		t.Run(tc.code, func(t *testing.T) {
			item := presentRun(ScanRun{Status: ScanStatusFailed, LastError: &raw, LastErrorCode: &tc.code})
			if item.LastError == nil || !strings.Contains(*item.LastError, tc.hint) ||
				strings.Contains(*item.LastError, "secret") || strings.Contains(*item.LastError, "/mnt") {
				t.Fatalf("missing or unsafe task diagnosis: %+v", item)
			}
		})
	}
}

func TestPresentRootUsesLatestScanAsStatusAuthority(t *testing.T) {
	completedAt := time.Date(2026, 8, 26, 1, 2, 3, 0, time.UTC)
	staleError := "stale root error"
	view := RootView{
		Root: Root{
			ID: "root", Name: "Music", Path: "music", Mode: libraryroot.ReadWrite,
			Enabled: true, Status: libraryroot.StatusScanning, LastError: &staleError, Version: 4,
			CreatedAt: completedAt.Add(-time.Hour), UpdatedAt: completedAt.Add(-time.Minute),
		},
		LatestRun: &ScanRun{
			ID: "scan", RootID: "root", RootVersion: 4, Status: ScanStatusCompleted,
			CompletedAt: &completedAt, CreatedAt: completedAt.Add(-time.Minute), UpdatedAt: completedAt,
		},
	}
	dto := PresentRoot(view)
	if dto.Status != libraryroot.StatusReady || dto.LastError != nil || dto.LastScanAt == nil || *dto.LastScanAt != formatTimestamp(completedAt) {
		t.Fatalf("completed root presentation = %#v", dto)
	}

	view.LatestRun.RootVersion = 3
	dto = PresentRoot(view)
	if dto.Status != libraryroot.StatusUnknown || dto.LastError != nil {
		t.Fatalf("stale completed root presentation = %#v", dto)
	}
}

func TestPresentRootNeverLeavesTerminalScanAsScanning(t *testing.T) {
	now := time.Date(2026, 8, 26, 2, 3, 4, 0, time.UTC)
	lastScanAt := now.Add(-time.Hour)
	for _, status := range []ScanStatus{ScanStatusPending, ScanStatusCancelled} {
		t.Run(string(status), func(t *testing.T) {
			dto := PresentRoot(RootView{
				Root: Root{
					ID: "root", Name: "Music", Path: "music", Mode: libraryroot.ReadWrite,
					Enabled: true, Status: libraryroot.StatusScanning, LastScanAt: &lastScanAt, Version: 2,
					CreatedAt: now.Add(-time.Hour), UpdatedAt: now,
				},
				LatestRun: &ScanRun{
					ID: "scan", RootID: "root", RootVersion: 2, Status: status,
					CreatedAt: now.Add(-time.Minute), UpdatedAt: now,
				},
			})
			if dto.Status != libraryroot.StatusReady {
				t.Fatalf("%s root status = %s", status, dto.Status)
			}
		})
	}
}

func TestPresentRootKeepsActualActiveScanAboveTerminalLatestRun(t *testing.T) {
	now := time.Date(2026, 8, 26, 3, 4, 5, 0, time.UTC)
	lastScanAt := now.Add(-time.Hour)
	dto := PresentRoot(RootView{
		Root: Root{
			ID: "root", Name: "Music", Path: "music", Mode: libraryroot.ReadWrite,
			Enabled: true, Status: libraryroot.StatusScanning, LastScanAt: &lastScanAt, Version: 3,
			CreatedAt: now.Add(-2 * time.Hour), UpdatedAt: now,
		},
		LatestRun: &ScanRun{
			ID: "newer-terminal-scan", RootID: "root", RootVersion: 3, Status: ScanStatusCompleted,
			CompletedAt: &now, CreatedAt: now.Add(-time.Minute), UpdatedAt: now,
		},
		ScanActive: true,
	})
	if dto.Status != libraryroot.StatusScanning || dto.LastError != nil {
		t.Fatalf("active scan root presentation = %#v", dto)
	}
}

func TestPresentRootTreatsQueuedScanAsActive(t *testing.T) {
	now := time.Date(2026, 8, 26, 4, 5, 6, 0, time.UTC)
	dto := PresentRoot(RootView{
		Root: Root{
			ID: "root", Name: "Music", Path: "music", Mode: libraryroot.ReadWrite,
			Enabled: true, Status: libraryroot.StatusReady, Version: 2,
			CreatedAt: now.Add(-time.Hour), UpdatedAt: now,
		},
		LatestRun: &ScanRun{
			ID: "queued-scan", RootID: "root", RootVersion: 2, Status: ScanStatusPending,
			CreatedAt: now, UpdatedAt: now,
		},
		ScanActive: true,
	})
	if dto.Status != libraryroot.StatusScanning {
		t.Fatalf("queued scan root status = %s", dto.Status)
	}
}
