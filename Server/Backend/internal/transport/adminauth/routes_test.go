package adminauthhttp

import (
	"context"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/shared/identitycontract"
	"xymusic/server/internal/transport/adminauth/session"
)

func TestCookiesAndCSRF(t *testing.T) {
	cookies := adminsession.ParseCookies("first=one; first=two; xymusic_admin_csrf=abcdefghijklmnop")
	if cookies["first"] != "one" {
		t.Fatalf("first cookie = %q", cookies["first"])
	}
	gin.SetMode(gin.TestMode)
	context, _ := gin.CreateTestContext(httptest.NewRecorder())
	context.Request = httptest.NewRequest(http.MethodPost, "/", nil)
	context.Request.Header.Set("X-CSRF-Token", "abcdefghijklmnop")
	if err := adminsession.RequireCSRF(context, cookies); err != nil {
		t.Fatal(err)
	}
	context.Request.Header.Set("X-CSRF-Token", "wrong")
	if err := adminsession.RequireCSRF(context, cookies); err == nil {
		t.Fatal("expected CSRF failure")
	}
}

func TestRequireAdminPrefersBearerAndRequiresCookieCSRF(t *testing.T) {
	service := &adminIdentityStub{actor: identitycontract.AuthenticatedActor{Role: identitycontract.RoleAdmin}}
	gin.SetMode(gin.TestMode)
	recorder := httptest.NewRecorder()
	context, _ := gin.CreateTestContext(recorder)
	context.Request = httptest.NewRequest(http.MethodPost, "/", nil)
	context.Request.Header.Set("Authorization", "Bearer direct")
	context.Request.Header.Set("Cookie", adminsession.AccessCookie+"=cookie-token")
	if _, err := adminsession.RequireAdmin(context, service, true); err != nil {
		t.Fatal(err)
	}
	if service.authorization != "Bearer direct" {
		t.Fatalf("authorization = %q", service.authorization)
	}

	context.Request.Header.Del("Authorization")
	context.Request.Header.Set("Cookie", adminsession.AccessCookie+"=cookie-token; "+adminsession.CSRFCookie+"=abcdefghijklmnop")
	context.Request.Header.Set("X-CSRF-Token", "abcdefghijklmnop")
	if _, err := adminsession.RequireAdmin(context, service, true); err != nil {
		t.Fatal(err)
	}
	if service.authorization != "Bearer cookie-token" {
		t.Fatalf("cookie authorization = %q", service.authorization)
	}
}

type adminIdentityStub struct {
	actor         identitycontract.AuthenticatedActor
	authorization string
}

func (stub *adminIdentityStub) Authenticate(_ context.Context, authorization string) (identitycontract.AuthenticatedActor, error) {
	stub.authorization = authorization
	return stub.actor, nil
}
