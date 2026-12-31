// Package adminsession resolves an administrator for incoming HTTP requests.
package adminsession

import (
	"context"
	"net/url"
	"strings"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/adminauth"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/identitycontract"
)

type Authenticator interface {
	Authenticate(context.Context, string) (identitycontract.AuthenticatedActor, error)
}

const (
	AccessCookie  = "xymusic_admin_access"
	RefreshCookie = "xymusic_admin_refresh"
	CSRFCookie    = "xymusic_admin_csrf"
)

func RequireAdmin(c *gin.Context, identityService Authenticator, mutation bool) (identitycontract.AuthenticatedActor, error) {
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
		return identitycontract.AuthenticatedActor{}, err
	}
	if actor.Role != identitycontract.RoleAdmin {
		return identitycontract.AuthenticatedActor{}, apperror.Forbidden("Administrator role is required")
	}
	if mutation && !authorizationPresent && cookies[AccessCookie] != "" {
		if err := RequireCSRF(c, cookies); err != nil {
			return identitycontract.AuthenticatedActor{}, err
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
