package libraryhttp

import (
	"context"
	"net/http"
	"strconv"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/library"
	"xymusic/server/internal/transport/httpserver"
)

type MemoriesAPI interface {
	Journal(context.Context, string, string, string, string, *int) (library.JournalPage, error)
	SaveNote(context.Context, string, string, library.NoteInput) (library.JournalRecord, error)
	DeleteNote(context.Context, string, string, int) error
	Memories(context.Context, string, string, string) (library.ListeningReport, error)
}

func (r *Routes) registerMemories(group *gin.RouterGroup) {
	group.GET("/journal", httpserver.Handle(r.private(r.journal)))
	group.PUT("/journal/:id", httpserver.Handle(r.private(r.saveNote)))
	group.DELETE("/journal/:id", httpserver.Handle(r.private(r.deleteNote)))
	group.GET("/memories", httpserver.Handle(r.private(r.memories)))
}
func (r *Routes) private(handler func(*gin.Context, string) error) func(*gin.Context) error {
	return func(c *gin.Context) error {
		c.Header("Cache-Control", "private, no-store")
		device, err := r.authenticate(c)
		if err != nil {
			return err
		}
		return handler(c, device.UserID)
	}
}
func (r *Routes) journal(c *gin.Context, user string) error {
	cursor, err := optionalLibraryCursor(c)
	if err != nil {
		return err
	}
	limit, err := optionalLibraryLimit(c)
	if err != nil {
		return err
	}
	result, err := r.service.Journal(c.Request.Context(), user, c.Query("trackId"), c.Query("q"), cursor, limit)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}
func (r *Routes) saveNote(c *gin.Context, user string) error {
	var input library.NoteInput
	if err := httpserver.DecodeJSON(c, &input); err != nil {
		return err
	}
	note, err := r.service.SaveNote(c.Request.Context(), user, c.Param("id"), input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, note)
	return nil
}
func (r *Routes) deleteNote(c *gin.Context, user string) error {
	version, err := strconv.Atoi(c.Query("version"))
	if err != nil {
		return routeLibraryValidationError()
	}
	if err = r.service.DeleteNote(c.Request.Context(), user, c.Param("id"), version); err != nil {
		return err
	}
	c.Status(http.StatusNoContent)
	return nil
}
func (r *Routes) memories(c *gin.Context, user string) error {
	out, err := r.service.Memories(c.Request.Context(), user, c.Query("date"), c.Query("zone"))
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, out)
	return nil
}
