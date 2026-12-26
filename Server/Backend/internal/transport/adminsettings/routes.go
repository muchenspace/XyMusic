package adminsettingshttp

import (
	"context"
	"errors"
	"net/http"
	"strconv"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/adminauth"
	"xymusic/server/internal/modules/adminsettings"
	"xymusic/server/internal/platform/httpserver"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/identifiers"
	"xymusic/server/internal/transport/adminauth"
)

type API interface {
	Settings() (adminsettings.SettingsDTO, error)
	TestDatabase(context.Context, adminsettings.DatabaseInput) (adminsettings.TestResponse, error)
	TestStorage(context.Context, adminsettings.StorageInput) (adminsettings.StorageTestResponse, error)
	TestMediaTools(context.Context, adminsettings.MediaToolsInput) (adminsettings.TestResponse, error)
	TestLocalLibrary(context.Context, *string) (adminsettings.LocalLibraryTestResponse, error)
	ApplyIdempotently(context.Context, string, string, adminsettings.UpdateInput) (adminsettings.IdempotentSettingsResult, error)
	SystemInformation(context.Context) (adminsettings.SystemInformationDTO, error)
}

type Routes struct {
	service  API
	identity adminauth.Identity
}

func NewRoutes(service API, identity adminauth.Identity) (*Routes, error) {
	if service == nil || identity == nil {
		return nil, errors.New("admin settings service and identity are required")
	}
	return &Routes{service: service, identity: identity}, nil
}

func (routes *Routes) Register(router gin.IRouter) {
	admin := router.Group("/api/v1/admin")
	admin.GET("/settings", httpserver.Handle(routes.settings))
	admin.PATCH("/settings", httpserver.Handle(routes.apply))
	admin.POST("/settings/test/database", httpserver.Handle(routes.testDatabase))
	admin.POST("/settings/test/storage", httpserver.Handle(routes.testStorage))
	admin.POST("/settings/test/media-tools", httpserver.Handle(routes.testMediaTools))
	admin.POST("/settings/test/local-library", httpserver.Handle(routes.testLocalLibrary))
	admin.GET("/system", httpserver.Handle(routes.systemInformation))
}

func (routes *Routes) settings(c *gin.Context) error {
	if _, err := adminauthhttp.RequireAdmin(c, routes.identity, false); err != nil {
		return err
	}
	result, err := routes.service.Settings()
	if err != nil {
		return err
	}
	c.Header("Cache-Control", "no-store")
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) apply(c *gin.Context) error {
	actor, err := adminauthhttp.RequireAdmin(c, routes.identity, true)
	if err != nil {
		return err
	}
	var input adminsettings.UpdateInput
	if err := httpserver.DecodeStrictJSON(c, &input); err != nil {
		return err
	}
	if input.ExpectedVersion < 1 || !input.HasUpdate() {
		return routeValidationError()
	}
	key := c.GetHeader("Idempotency-Key")
	if !identifiers.IsIdempotencyKey(key) {
		return apperror.Validation("Idempotency-Key is invalid")
	}
	result, err := routes.service.ApplyIdempotently(
		c.Request.Context(), actor.UserID, key, input,
	)
	if err != nil {
		return err
	}
	c.Header("X-Idempotent-Replay", strconv.FormatBool(result.Replayed))
	c.JSON(result.Status, result.Body)
	return nil
}

func (routes *Routes) testDatabase(c *gin.Context) error {
	if _, err := adminauthhttp.RequireAdmin(c, routes.identity, true); err != nil {
		return err
	}
	var input adminsettings.DatabaseInput
	if err := httpserver.DecodeStrictJSON(c, &input); err != nil {
		return err
	}
	result, err := routes.service.TestDatabase(c.Request.Context(), input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) testStorage(c *gin.Context) error {
	if _, err := adminauthhttp.RequireAdmin(c, routes.identity, true); err != nil {
		return err
	}
	var input adminsettings.StorageInput
	if err := httpserver.DecodeStrictJSON(c, &input); err != nil {
		return err
	}
	result, err := routes.service.TestStorage(c.Request.Context(), input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) testMediaTools(c *gin.Context) error {
	if _, err := adminauthhttp.RequireAdmin(c, routes.identity, true); err != nil {
		return err
	}
	var input adminsettings.MediaToolsInput
	if err := httpserver.DecodeStrictJSON(c, &input); err != nil {
		return err
	}
	result, err := routes.service.TestMediaTools(c.Request.Context(), input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) testLocalLibrary(c *gin.Context) error {
	if _, err := adminauthhttp.RequireAdmin(c, routes.identity, true); err != nil {
		return err
	}
	var input struct {
		Directory *string `json:"directory,omitempty"`
	}
	if err := httpserver.DecodeStrictJSON(c, &input); err != nil {
		return err
	}
	result, err := routes.service.TestLocalLibrary(c.Request.Context(), input.Directory)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) systemInformation(c *gin.Context) error {
	if _, err := adminauthhttp.RequireAdmin(c, routes.identity, false); err != nil {
		return err
	}
	result, err := routes.service.SystemInformation(c.Request.Context())
	if err != nil {
		return err
	}
	c.Header("Cache-Control", "no-store")
	c.JSON(http.StatusOK, result)
	return nil
}

func routeValidationError() error {
	return apperror.Validation("请求参数不符合接口要求")
}
