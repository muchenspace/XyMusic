package adminsettings

func (input UpdateInput) HasUpdate() bool {
	return input.Database != nil || input.Storage != nil || input.MediaTools != nil ||
		input.LocalLibrary != nil || input.Registration != nil ||
		input.Security != nil || input.HTTP != nil
}
