package httpserver

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"

	"github.com/gin-gonic/gin"
)

func BenchmarkGzipCatalogResponse(b *testing.B) {
	gin.SetMode(gin.TestMode)
	for _, count := range []int{20, 1000} {
		b.Run(strconv.Itoa(count), func(b *testing.B) {
			items := make([]map[string]string, count)
			for index := range items {
				id := strconv.Itoa(index)
				items[index] = map[string]string{
					"id": id, "title": "曲目 " + id, "artist": "艺术家 " + strconv.Itoa(index%120),
					"artwork": "/api/v1/assets/0123456789abcdef/native-artwork-" + id,
				}
			}
			payload, err := json.Marshal(items)
			if err != nil {
				b.Fatal(err)
			}
			engine := gin.New()
			engine.Use(GzipJSON())
			engine.GET("/tracks", func(c *gin.Context) {
				c.Data(http.StatusOK, "application/json", payload)
			})
			request := httptest.NewRequest(http.MethodGet, "/tracks", nil)
			request.Header.Set("Accept-Encoding", "gzip")
			b.ReportAllocs()
			var size int
			for b.Loop() {
				response := httptest.NewRecorder()
				engine.ServeHTTP(response, request)
				size = response.Body.Len()
			}
			b.ReportMetric(float64(size), "compressed_B")
		})
	}
}
