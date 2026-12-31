package profilehttp

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"

	"github.com/gin-gonic/gin"
	"github.com/google/uuid"

	"xymusic/server/internal/modules/profile"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/identitycontract"
	"xymusic/server/internal/shared/mutationresult"
	"xymusic/server/internal/shared/textlength"
	"xymusic/server/internal/transport/httpserver"
)

type Application interface {
	GetCurrentUser(context.Context, string) (identitycontract.CurrentUserDTO, error)
	UpdateCurrentUser(context.Context, string, string, profile.UpdateProfileInput) (mutationresult.Result[identitycontract.CurrentUserDTO], error)
	CreateAvatarUpload(context.Context, string, string, profile.CreateAvatarUploadInput) (mutationresult.Result[profile.AvatarUploadDTO], error)
	UploadDirect(context.Context, string, string, io.Reader, int64) error
	CompleteAvatarUpload(context.Context, string, string, string, profile.CompleteAvatarUploadInput) (mutationresult.Result[identitycontract.CurrentUserDTO], error)
}

type Routes struct {
	authenticator profile.Authenticator
	application   Application
}

func NewRoutes(authenticator profile.Authenticator, application Application) *Routes {
	return &Routes{authenticator: authenticator, application: application}
}

func (routes *Routes) Register(engine *gin.Engine) {
	users := engine.Group("/api/v1/users")
	users.GET("/me", httpserver.Handle(routes.getCurrentUser))
	users.PATCH("/me", httpserver.Handle(routes.updateCurrentUser))
	users.POST("/me/avatar/uploads", httpserver.Handle(routes.createAvatarUpload))
	users.PUT("/me/avatar/uploads/:id", httpserver.Handle(routes.uploadAvatarDirect))
	users.POST("/me/avatar/uploads/:id/complete", httpserver.Handle(routes.completeAvatarUpload))
}

func (routes *Routes) uploadAvatarDirect(c *gin.Context) error {
	uploadID := c.Param("id")
	if _, err := uuid.Parse(uploadID); err != nil {
		return apperror.Validation("id must be a UUID")
	}
	actor, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	err = routes.application.UploadDirect(c.Request.Context(), actor.UserID, uploadID, c.Request.Body, c.Request.ContentLength)
	if err != nil {
		return err
	}
	c.Status(http.StatusOK)
	return nil
}

func (routes *Routes) getCurrentUser(c *gin.Context) error {
	actor, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.application.GetCurrentUser(c.Request.Context(), actor.UserID)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) updateCurrentUser(c *gin.Context) error {
	var input profile.UpdateProfileInput
	if err := decodeProfileJSON(c, &input); err != nil {
		return err
	}
	if err := validateUpdateProfileContract(input); err != nil {
		return err
	}
	actor, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.application.UpdateCurrentUser(
		c.Request.Context(),
		actor.UserID,
		c.GetHeader("Idempotency-Key"),
		input,
	)
	if err != nil {
		return err
	}
	c.Header("X-Idempotent-Replay", formatReplay(result.Replayed))
	c.JSON(http.StatusOK, result.Body)
	return nil
}

func (routes *Routes) createAvatarUpload(c *gin.Context) error {
	var input profile.CreateAvatarUploadInput
	if err := decodeProfileJSON(c, &input); err != nil {
		return err
	}
	if err := validateCreateAvatarUploadContract(input); err != nil {
		return err
	}
	actor, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.application.CreateAvatarUpload(
		c.Request.Context(),
		actor.UserID,
		c.GetHeader("Idempotency-Key"),
		input,
	)
	if err != nil {
		return err
	}
	result.Body.UploadURL = avatarUploadPath(result.Body.ID)
	result.Body.UploadPath = result.Body.UploadURL
	c.Header("X-Idempotent-Replay", formatReplay(result.Replayed))
	c.JSON(http.StatusCreated, result.Body)
	return nil
}

// avatarUploadPath assembles the avatar upload URL in the transport layer; the
// service returns only the upload data.
func avatarUploadPath(uploadID string) string {
	return "/api/v1/users/me/avatar/uploads/" + uploadID
}

func (routes *Routes) completeAvatarUpload(c *gin.Context) error {
	uploadID := c.Param("id")
	if _, err := uuid.Parse(uploadID); err != nil {
		return apperror.Validation("id must be a UUID")
	}
	var input profile.CompleteAvatarUploadInput
	if err := decodeProfileJSON(c, &input); err != nil {
		return err
	}
	actor, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.application.CompleteAvatarUpload(
		c.Request.Context(),
		actor.UserID,
		uploadID,
		c.GetHeader("Idempotency-Key"),
		input,
	)
	if err != nil {
		return err
	}
	c.Header("X-Idempotent-Replay", formatReplay(result.Replayed))
	c.JSON(http.StatusOK, result.Body)
	return nil
}

func (routes *Routes) authenticate(c *gin.Context) (identitycontract.AuthenticatedActor, error) {
	if routes.authenticator == nil {
		return identitycontract.AuthenticatedActor{}, apperror.Unauthorized(
			apperror.CodeAuthenticationRequired,
			"Authentication is required",
		)
	}
	return routes.authenticator.Authenticate(c.Request.Context(), c.GetHeader("Authorization"))
}

func formatReplay(value bool) string {
	if value {
		return "true"
	}
	return "false"
}

func decodeProfileJSON(c *gin.Context, destination any) error {
	if c == nil || c.Request == nil || c.Request.Body == nil || c.Request.Body == http.NoBody {
		return profileRouteValidationError()
	}
	decoder := json.NewDecoder(c.Request.Body)
	if err := decoder.Decode(destination); err != nil {
		var maximumBytesError *http.MaxBytesError
		if errors.As(err, &maximumBytesError) {
			return apperror.PayloadTooLarge("Request body exceeds the permitted size")
		}
		return profileRouteValidationError()
	}
	var trailing any
	if err := decoder.Decode(&trailing); !errors.Is(err, io.EOF) {
		return profileRouteValidationError()
	}
	return nil
}

func validateUpdateProfileContract(input profile.UpdateProfileInput) error {
	if input.ExpectedVersion < 1 || (!input.DisplayName.Set && !input.Bio.Set) {
		return profileRouteValidationError()
	}
	if input.DisplayName.Set {
		length := textlength.UTF16(input.DisplayName.Value)
		if length < 1 || length > 64 {
			return profileRouteValidationError()
		}
	}
	if input.Bio.Set && input.Bio.Value != nil && textlength.UTF16(*input.Bio.Value) > 500 {
		return profileRouteValidationError()
	}
	return nil
}

func validateCreateAvatarUploadContract(input profile.CreateAvatarUploadInput) error {
	fileNameLength := textlength.UTF16(input.FileName)
	if fileNameLength < 1 || fileNameLength > 255 ||
		(input.ContentType != "image/jpeg" && input.ContentType != "image/png" && input.ContentType != "image/webp") ||
		input.SizeBytes < 1 || input.SizeBytes > profile.AvatarMaximumBytes ||
		!profile.ValidChecksum(input.ChecksumSHA256) {
		return profileRouteValidationError()
	}
	return nil
}

func profileRouteValidationError() error {
	return apperror.Validation("请求参数不符合接口要求")
}
