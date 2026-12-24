package setuphttp

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"strings"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/config"
	"xymusic/server/internal/modules/setup"
	"xymusic/server/internal/platform/httpserver"
	"xymusic/server/internal/shared/apperror"
)

type API interface {
	Status() setup.StatusResponse
	RequireSetup() error
	TestHTTP(context.Context, setup.HTTPInput) (setup.OKResponse, error)
	TestPaths(context.Context, setup.PathsInput) (setup.PathsTestResponse, error)
	TestDatabase(context.Context, setup.DatabaseTestInput) (setup.DatabaseTestResponse, error)
	TestStorage(context.Context, setup.StorageInput) (setup.StorageTestResponse, error)
	TestMedia(context.Context, setup.MediaInput) (setup.MediaTestResponse, error)
	TestSource(context.Context, setup.SourceInput) (setup.SourceTestResponse, error)
	TestAdministrator(context.Context, setup.AdministratorInput) (setup.OKResponse, error)
	Complete(context.Context, setup.SetupInput) (setup.CompletionResponse, error)
}

// RegisterRoutes installs the first-run setup HTTP routes.
func RegisterRoutes(router gin.IRouter, service API) {
	group := router.Group("/api/setup")
	group.GET("/status", func(c *gin.Context) {
		c.Header("Cache-Control", "no-store")
		c.JSON(http.StatusOK, service.Status())
	})
	group.POST("/http/test", setupHandler(service.RequireSetup, service.TestHTTP))
	group.POST("/paths/test", setupHandler(service.RequireSetup, service.TestPaths))
	group.POST("/database/test", setupHandler(service.RequireSetup, service.TestDatabase))
	group.POST("/storage/test", setupHandler(service.RequireSetup, service.TestStorage))
	group.POST("/media/test", setupHandler(service.RequireSetup, service.TestMedia))
	group.POST("/source/test", setupHandler(service.RequireSetup, service.TestSource))
	group.POST("/administrator/test", setupHandler(service.RequireSetup, service.TestAdministrator))
	group.POST("/complete", httpserver.Handle(func(c *gin.Context) error {
		var input setup.SetupInput
		if err := decodeSetupJSON(c, &input); err != nil {
			return err
		}
		if err := service.RequireSetup(); err != nil {
			return err
		}
		response, err := service.Complete(c.Request.Context(), input)
		if err != nil {
			return err
		}
		c.Header("Cache-Control", "no-store")
		c.JSON(http.StatusOK, response)
		return nil
	}))
}

func setupHandler[Input any, Output any](
	requireSetup func() error,
	operation func(context.Context, Input) (Output, error),
) gin.HandlerFunc {
	return httpserver.Handle(func(c *gin.Context) error {
		var input Input
		if err := decodeSetupJSON(c, &input); err != nil {
			return err
		}
		if err := requireSetup(); err != nil {
			return err
		}
		response, err := operation(c.Request.Context(), input)
		if err != nil {
			return err
		}
		c.Header("Cache-Control", "no-store")
		c.JSON(http.StatusOK, response)
		return nil
	})
}

func decodeSetupJSON(c *gin.Context, target any) error {
	contentType := strings.TrimSpace(c.GetHeader("Content-Type"))
	mediaType, _, err := mime.ParseMediaType(contentType)
	if err != nil || mediaType != "application/json" {
		return apperror.Validation("Setup requests must use application/json")
	}
	c.Request.Body = http.MaxBytesReader(c.Writer, c.Request.Body, config.MaxStructuredRequestBodyBytes)
	decoder := json.NewDecoder(c.Request.Body)
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(target); err != nil {
		var maximumBytes *http.MaxBytesError
		if errors.As(err, &maximumBytes) {
			return apperror.PayloadTooLarge("Setup request body is too large")
		}
		return apperror.New(
			apperror.CodeValidationError,
			"请求内容无法解析",
			apperror.WithCause(err),
		)
	}
	var trailing any
	if err := decoder.Decode(&trailing); !errors.Is(err, io.EOF) {
		return apperror.Validation("Setup request body must contain one JSON document")
	}
	return nil
}
