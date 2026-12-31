package runtimeinfo

const (
	SourceSetup   = "setup"
	SourceManaged = "managed"
	PhaseReady    = "READY"
)

type Status struct {
	Phase      string
	Source     string
	Generation int
	StartedAt  *string
	LastError  *string
}
