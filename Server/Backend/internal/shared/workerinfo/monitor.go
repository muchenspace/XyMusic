package workerinfo

type Snapshot struct {
	Mode         string  `json:"mode"`
	State        string  `json:"state"`
	Responsive   bool    `json:"responsive"`
	Synchronized bool    `json:"synchronized"`
	Available    bool    `json:"available"`
	UpdatedAt    *string `json:"updatedAt"`
}
