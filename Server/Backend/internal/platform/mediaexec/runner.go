// Package mediaexec runs external media tools (ffprobe/ffmpeg) with a
// timeout and reports their exit state without treating a non-zero exit as a
// transport error. The media inspectors share this contract.
package mediaexec

import (
	"context"
	"errors"
	"os/exec"
	"time"

	"xymusic/server/internal/platform/processio"
)

const (
	maxCommandStdoutBytes = 4 << 20
	maxCommandStderrBytes = 256 << 10
)

type CommandResult struct {
	Stdout   string
	Stderr   string
	ExitCode int
	TimedOut bool
}

type CommandRunner interface {
	Run(context.Context, string, []string, time.Duration) (CommandResult, error)
}

// OSCommandRunner executes the command on the host OS. A timeout is reported
// through CommandResult.TimedOut with ExitCode -1, and a non-zero exit code is
// reported through CommandResult.ExitCode without an error.
type OSCommandRunner struct{}

func (OSCommandRunner) Run(
	ctx context.Context,
	executable string,
	arguments []string,
	timeout time.Duration,
) (CommandResult, error) {
	commandContext, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	command := exec.CommandContext(commandContext, executable, arguments...)
	command.WaitDelay = 2 * time.Second
	stdout := processio.NewHeadBuffer(maxCommandStdoutBytes)
	stderr := processio.NewHeadBuffer(maxCommandStderrBytes)
	command.Stdout = stdout
	command.Stderr = stderr
	err := command.Run()
	if errors.Is(commandContext.Err(), context.DeadlineExceeded) {
		return CommandResult{Stdout: stdout.String(), Stderr: stderr.String(), TimedOut: true, ExitCode: -1}, nil
	}
	if stdout.Truncated() {
		return CommandResult{}, errors.New("media command stdout exceeded buffer limit")
	}
	result := CommandResult{Stdout: stdout.String(), Stderr: stderr.String()}
	if err == nil {
		return result, nil
	}
	var exitError *exec.ExitError
	if errors.As(err, &exitError) {
		result.ExitCode = exitError.ExitCode()
		return result, nil
	}
	return CommandResult{}, err
}
