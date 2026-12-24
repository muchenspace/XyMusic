package adminauthhttp

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/url"
	"strings"

	"github.com/gin-gonic/gin"
	"github.com/google/uuid"

	"xymusic/server/internal/modules/adminauth"
	"xymusic/server/internal/modules/identity"
	"xymusic/server/internal/platform/httpserver"
	"xymusic/server/internal/shared/apperror"
)

const (
	AccessCookie  = "xymusic_admin_access"
	RefreshCookie = "xymusic_admin_refresh"
	CSRFCookie    = "xymusic_admin_csrf"
)

type API interface {
	Login(context.Context, string, adminauth.LoginInput) (adminauth.LoginResult, error)
	Refresh(context.Context, string, string, string, adminauth.CSRFProof) (adminauth.RefreshResult, error)
	Session(context.Context, identity.AuthenticatedActor) (identity.CurrentUserDTO, error)
	Logout(context.Context, identity.AuthenticatedActor) error
	AccessTokenTTLSeconds() int
	RefreshTokenTTLSeconds() int
}

type Routes struct {
	service       API
	authenticator adminauth.Identity
	trusted       map[string]struct{}
}

func NewRoutes(service API, identityService adminauth.Identity, trustedProxies []string) (*Routes, error) {
	if identityService == nil || service == nil {
		return nil, errors.New("admin auth identity and service are required")
	}
	trusted := make(map[string]struct{}, len(trustedProxies))
	for _, address := range trustedProxies {
		normalized := normalizeIP(address)
		if normalized == "" {
			return nil, errors.New("trusted proxy address is invalid")
		}
		trusted[normalized] = struct{}{}
	}
	return &Routes{service: service, trusted: trusted, authenticator: identityService}, nil
}

func (routes *Routes) Register(router gin.IRouter) {
	auth := router.Group("/api/v1/admin/auth")
	auth.POST("/login", httpserver.Handle(routes.login))
	auth.GET("/session", httpserver.Handle(routes.session))
	auth.POST("/refresh", httpserver.Handle(routes.refresh))
	auth.POST("/logout", httpserver.Handle(routes.logout))
}

func (routes *Routes) login(c *gin.Context) error {
	var input struct {
		Username       string `json:"username"`
		Password       string `json:"password"`
		InstallationID string `json:"installationId"`
		DeviceName     string `json:"deviceName,omitempty"`
	}
	if err := httpserver.DecodeJSON(c, &input); err != nil {
		return err
	}
	if len([]rune(input.Username)) < 3 || len([]rune(input.Username)) > 254 || len([]rune(input.Password)) < 1 || len([]rune(input.Password)) > 128 {
		return routeValidationError()
	}
	if _, err := uuid.Parse(input.InstallationID); err != nil {
		return routeValidationError()
	}
	if input.DeviceName != "" && (len([]rune(input.DeviceName)) < 1 || len([]rune(input.DeviceName)) > 100) {
		return routeValidationError()
	}
	result, err := routes.service.Login(c.Request.Context(), c.ClientIP(), adminauth.LoginInput{
		Username: input.Username, Password: input.Password,
		InstallationID: input.InstallationID, DeviceName: input.DeviceName,
	})
	if err != nil {
		return err
	}
	routes.writeSession(c, result.Session, result.CSRFToken)
	return nil
}

func (routes *Routes) session(c *gin.Context) error {
	actor, err := RequireAdmin(c, routes.authenticator, false)
	if err != nil {
		return err
	}
	user, err := routes.service.Session(c.Request.Context(), actor)
	if err != nil {
		return err
	}
	response := gin.H{"user": user}
	if csrf := ParseCookies(c.GetHeader("Cookie"))[CSRFCookie]; csrf != "" {
		response["csrfToken"] = csrf
	}
	c.Header("Cache-Control", "no-store")
	c.JSON(http.StatusOK, response)
	return nil
}

func (routes *Routes) refresh(c *gin.Context) error {
	cookies := ParseCookies(c.GetHeader("Cookie"))
	result, err := routes.service.Refresh(
		c.Request.Context(), c.ClientIP(), cookies[RefreshCookie],
		c.GetHeader("Idempotency-Key"),
		adminauth.CSRFProof{Cookie: cookies[CSRFCookie], Header: c.GetHeader("X-CSRF-Token")},
	)
	if err != nil {
		return err
	}
	routes.writeSession(c, result.Session, result.CSRFToken)
	return nil
}

func (routes *Routes) logout(c *gin.Context) error {
	actor, err := RequireAdmin(c, routes.authenticator, true)
	if err != nil {
		return err
	}
	if err := routes.service.Logout(c.Request.Context(), actor); err != nil {
		return err
	}
	secure := routes.secureRequest(c.Request)
	appendSessionCookie(c, AccessCookie, "", "/api/v1/admin", 0, true, secure)
	appendSessionCookie(c, RefreshCookie, "", "/api/v1/admin/auth/refresh", 0, true, secure)
	appendSessionCookie(c, CSRFCookie, "", "/", 0, false, secure)
	c.Header("Cache-Control", "no-store")
	c.Status(http.StatusNoContent)
	return nil
}

func (routes *Routes) writeSession(c *gin.Context, session identity.AuthSessionDTO, csrf string) {
	secure := routes.secureRequest(c.Request)
	appendSessionCookie(c, AccessCookie, session.Tokens.AccessToken, "/api/v1/admin", routes.service.AccessTokenTTLSeconds(), true, secure)
	appendSessionCookie(c, RefreshCookie, session.Tokens.RefreshToken, "/api/v1/admin/auth/refresh", routes.service.RefreshTokenTTLSeconds(), true, secure)
	appendSessionCookie(c, CSRFCookie, csrf, "/", routes.service.RefreshTokenTTLSeconds(), false, secure)
	c.Header("Cache-Control", "no-store")
	c.JSON(http.StatusOK, gin.H{"user": session.User, "csrfToken": csrf})
}

func RequireAdmin(c *gin.Context, identityService adminauth.Identity, mutation bool) (identity.AuthenticatedActor, error) {
	cookies := ParseCookies(c.GetHeader("Cookie"))
	authorization, authorizationPresent := c.Request.Header["Authorization"]
	authorizationValue := ""
	if authorizationPresent {
		if len(authorization) > 0 {
			authorizationValue = authorization[0]
		}
	} else if token := cookies[AccessCookie]; token != "" {
		authorizationValue = "Bearer " + token
	}
	actor, err := identityService.Authenticate(c.Request.Context(), authorizationValue)
	if err != nil {
		return identity.AuthenticatedActor{}, err
	}
	if actor.Role != identity.RoleAdmin {
		return identity.AuthenticatedActor{}, apperror.Forbidden("Administrator role is required")
	}
	if mutation && !authorizationPresent && cookies[AccessCookie] != "" {
		if err := RequireCSRF(c, cookies); err != nil {
			return identity.AuthenticatedActor{}, err
		}
	}
	return actor, nil
}

func RequireCSRF(c *gin.Context, cookies map[string]string) error {
	return adminauth.VerifyCSRF(cookies[CSRFCookie], c.GetHeader("X-CSRF-Token"))
}

func ParseCookies(header string) map[string]string {
	result := make(map[string]string)
	for _, pair := range strings.Split(header, ";") {
		separator := strings.IndexByte(pair, '=')
		if separator < 1 {
			continue
		}
		name := strings.TrimSpace(pair[:separator])
		if name == "" {
			continue
		}
		if _, exists := result[name]; exists {
			continue
		}
		value, err := url.PathUnescape(strings.TrimSpace(pair[separator+1:]))
		if err == nil {
			result[name] = value
		}
	}
	return result
}

func appendSessionCookie(c *gin.Context, name, value, path string, maxAge int, httpOnly, secure bool) {
	if maxAge == 0 {
		maxAge = -1
	}
	sameSite := http.SameSiteStrictMode
	if secure {
		sameSite = http.SameSiteNoneMode
	}
	cookie := (&http.Cookie{Name: name, Value: value, Path: path, MaxAge: maxAge, HttpOnly: httpOnly, Secure: secure, SameSite: sameSite}).String()
	c.Writer.Header().Add("Set-Cookie", cookie)
}

func (routes *Routes) secureRequest(request *http.Request) bool {
	if request.TLS != nil {
		return true
	}
	direct := normalizeIP(remoteHost(request.RemoteAddr))
	if _, trusted := routes.trusted[direct]; !trusted {
		return false
	}
	values := strings.Split(request.Header.Get("X-Forwarded-Proto"), ",")
	if len(values) == 0 || len(values) > 32 {
		return false
	}
	for index := range values {
		values[index] = strings.ToLower(strings.TrimSpace(values[index]))
		if values[index] != "http" && values[index] != "https" {
			return false
		}
	}
	return values[len(values)-1] == "https"
}

func normalizeIP(value string) string {
	value = strings.TrimSpace(strings.ToLower(value))
	if strings.HasPrefix(value, "::ffff:") && net.ParseIP(value[7:]) != nil {
		value = value[7:]
	}
	if net.ParseIP(value) == nil {
		return ""
	}
	return value
}

func remoteHost(address string) string {
	host, _, err := net.SplitHostPort(address)
	if err == nil {
		return host
	}
	return address
}

func routeValidationError() error { return apperror.Validation("请求参数不符合接口要求") }
