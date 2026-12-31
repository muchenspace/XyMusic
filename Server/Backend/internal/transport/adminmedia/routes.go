package adminmediahttp

import (
	"context"
	"io"
	"net/http"
	"strconv"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/adminmedia"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/identifiers"
	"xymusic/server/internal/transport/adminauth/session"
	"xymusic/server/internal/transport/httpserver"
)

type Application interface {
	CreateUpload(c context.Context, actorID string, idempotencyKey string, input adminmedia.CreateUploadInput) (adminmedia.UploadReservationDTO, bool, error)
	UploadDirect(c context.Context, actorID string, uploadID string, body io.Reader, contentLength int64) error
	CompleteUpload(c context.Context, actorID string, uploadID string, idempotencyKey string, input adminmedia.CompleteUploadInput) (adminmedia.UploadCompletionDTO, bool, error)
}

type Routes struct {
	identity    adminsession.Authenticator
	application Application
}

func NewRoutes(identity adminsession.Authenticator, application Application) *Routes {
	return &Routes{identity: identity, application: application}
}

func (routes *Routes) Register(router gin.IRouter) {
	admin := router.Group("/api/v1/admin")
	admin.POST("/media/uploads", httpserver.Handle(routes.createUpload))
	admin.PUT("/media/uploads/:id/content", httpserver.Handle(routes.uploadDirect))
	admin.POST("/media/uploads/:id/complete", httpserver.Handle(routes.completeUpload))
}

func (routes *Routes) createUpload(c *gin.Context) error {
	actor, err := adminsession.RequireAdmin(c, routes.identity, true)
	if err != nil {
		return err
	}
	var input adminmedia.CreateUploadInput
	if err := httpserver.DecodeJSON(c, &input); err != nil {
		return err
	}
	result, replayed, err := routes.application.CreateUpload(
		c.Request.Context(),
		actor.UserID,
		c.GetHeader("Idempotency-Key"),
		input,
	)
	if err != nil {
		return err
	}
	result.UploadURL = mediaUploadContentPath(result.ID)
	result.UploadPath = result.UploadURL
	c.Header("X-Idempotent-Replay", strconv.FormatBool(replayed))
	c.JSON(http.StatusCreated, result)
	return nil
}

// mediaUploadContentPath assembles the upload content URL in the transport
// layer; the service returns only the reservation data.
func mediaUploadContentPath(uploadID string) string {
	return "/api/v1/admin/media/uploads/" + uploadID + "/content"
}

func (routes *Routes) uploadDirect(c *gin.Context) error {
	actor, err := adminsession.RequireAdmin(c, routes.identity, true)
	if err != nil {
		return err
	}
	uploadID := c.Param("id")
	if !identifiers.IsUUID(uploadID) {
		return apperror.Validation("id must be a UUID")
	}
	err = routes.application.UploadDirect(c.Request.Context(), actor.UserID, uploadID, c.Request.Body, c.Request.ContentLength)
	if err != nil {
		return err
	}
	c.Status(http.StatusOK)
	return nil
}

func (routes *Routes) completeUpload(c *gin.Context) error {
	actor, err := adminsession.RequireAdmin(c, routes.identity, true)
	if err != nil {
		return err
	}
	uploadID := c.Param("id")
	if !identifiers.IsUUID(uploadID) {
		return apperror.Validation("id must be a UUID")
	}
	var input adminmedia.CompleteUploadInput
	if err := httpserver.DecodeJSON(c, &input); err != nil {
		return err
	}
	result, replayed, err := routes.application.CompleteUpload(
		c.Request.Context(),
		actor.UserID,
		uploadID,
		c.GetHeader("Idempotency-Key"),
		input,
	)
	if err != nil {
		return err
	}
	c.Header("X-Idempotent-Replay", strconv.FormatBool(replayed))
	c.JSON(http.StatusOK, result)
	return nil
}
