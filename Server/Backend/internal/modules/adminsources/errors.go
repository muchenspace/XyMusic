package adminsources

import "errors"

var (
	ErrDefaultRootDismissed                 = errors.New("configured default music source was dismissed")
	ErrEmptyScanCleanupRequiresConfirmation = errors.New("an empty scan requires confirmation before removing existing catalog records")
	ErrScanRootUnavailable                  = errors.New("the scan root is unavailable or changed during the scan")
)
