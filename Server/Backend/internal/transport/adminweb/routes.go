package adminwebhttp

import (
	"errors"
	"io/fs"
	"mime"
	"net/http"
	"path"
	"strconv"
	"strings"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/transport/httpserver"
)

type Assets struct {
	Files http.FileSystem
}

func (assets *Assets) Register(engine *gin.Engine) {
	engine.GET("/", func(c *gin.Context) {
		c.Header("Cache-Control", "no-store")
		c.Header("Location", "/admin/")
		c.Status(http.StatusFound)
	})
	redirectAdmin := func(c *gin.Context) {
		location := "/admin/"
		if c.Request.URL.RawQuery != "" {
			location += "?" + c.Request.URL.RawQuery
		}
		c.Header("Cache-Control", "no-store")
		c.Header("Location", location)
		c.Status(http.StatusPermanentRedirect)
	}
	engine.GET("/admin", redirectAdmin)
	engine.HEAD("/admin", redirectAdmin)
	engine.GET("/admin/*assetPath", assets.serve)
	engine.HEAD("/admin/*assetPath", assets.serve)
	methodNotAllowed := func(c *gin.Context) {
		c.Header("Allow", "GET, HEAD")
		c.Header("Cache-Control", "no-store")
		c.Status(http.StatusMethodNotAllowed)
	}
	for _, method := range []string{
		http.MethodPost, http.MethodPut, http.MethodPatch, http.MethodDelete,
		http.MethodOptions, http.MethodConnect, http.MethodTrace,
	} {
		engine.Handle(method, "/admin", methodNotAllowed)
		engine.Handle(method, "/admin/*assetPath", methodNotAllowed)
	}
}

func (assets *Assets) serve(c *gin.Context) {
	rawPath := strings.TrimPrefix(c.Param("assetPath"), "/")
	if rawPath == "" {
		rawPath = "index.html"
	}
	file, err := assets.Files.Open(rawPath)
	if errors.Is(err, fs.ErrInvalid) {
		httpserver.WriteError(c, apperror.Validation("管理后台资源路径无效，请刷新页面后重试。"))
		return
	}
	if err != nil && !errors.Is(err, fs.ErrNotExist) {
		httpserver.WriteError(c, err)
		return
	}
	if errors.Is(err, fs.ErrNotExist) {
		if path.Ext(rawPath) != "" {
			httpserver.WriteError(c, apperror.NotFound("管理后台静态资源不存在，请刷新页面后重试。"))
			return
		}
		file, err = assets.Files.Open("index.html")
		if err != nil {
			unavailable(c)
			return
		}
	}
	defer file.Close()
	info, err := file.Stat()
	if err != nil {
		httpserver.WriteError(c, err)
		return
	}
	if info.IsDir() {
		unavailable(c)
		return
	}
	index := strings.EqualFold(info.Name(), "index.html")
	extension := strings.ToLower(path.Ext(info.Name()))
	contentType := contentTypes[extension]
	if contentType == "" {
		contentType = mime.TypeByExtension(extension)
	}
	if contentType == "" {
		contentType = "application/octet-stream"
	}
	compressed := false
	if extension == ".js" || extension == ".css" {
		c.Writer.Header().Add("Vary", "Accept-Encoding")
		if c.GetHeader("Range") == "" && httpserver.AcceptsGzip(c.Request) {
			if sidecar, openErr := assets.Files.Open(rawPath + ".gz"); openErr == nil {
				defer sidecar.Close()
				if meta, statErr := sidecar.Stat(); statErr == nil && meta.Mode().IsRegular() && !meta.ModTime().Before(info.ModTime()) {
					file, info, compressed = sidecar, meta, true
				}
			}
		}
	}
	if index {
		c.Header("Cache-Control", "no-store")
	} else {
		c.Header("Cache-Control", "public, max-age=31536000, immutable")
	}
	c.Header("Content-Type", contentType)
	c.Header("Content-Security-Policy", strings.Join([]string{
		"default-src 'self'",
		"script-src 'self'",
		"style-src 'self' 'unsafe-inline'",
		"img-src 'self' data: blob: http: https:",
		"font-src 'self' data:",
		"connect-src 'self'",
		"object-src 'none'",
		"base-uri 'self'",
		"frame-ancestors 'none'",
	}, "; "))
	if compressed {
		c.Header("Content-Encoding", "gzip")
		c.Header("Content-Length", strconv.FormatInt(info.Size(), 10))
	}
	http.ServeContent(c.Writer, c.Request, info.Name(), info.ModTime(), file)
}

func unavailable(c *gin.Context) {
	c.Header("Cache-Control", "no-store")
	c.Header("Retry-After", "5")
	c.JSON(http.StatusServiceUnavailable, gin.H{
		"code":   "ADMIN_WEB_UNAVAILABLE",
		"detail": "管理后台尚未构建，请先完成管理后台生产构建。",
	})
}

var contentTypes = map[string]string{
	".css":         "text/css; charset=utf-8",
	".html":        "text/html; charset=utf-8",
	".ico":         "image/x-icon",
	".jpeg":        "image/jpeg",
	".jpg":         "image/jpeg",
	".js":          "text/javascript; charset=utf-8",
	".json":        "application/json; charset=utf-8",
	".png":         "image/png",
	".svg":         "image/svg+xml",
	".webmanifest": "application/manifest+json; charset=utf-8",
	".webp":        "image/webp",
	".woff2":       "font/woff2",
}
