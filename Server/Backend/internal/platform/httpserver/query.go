package httpserver

import "github.com/gin-gonic/gin"

// LastQueryValue returns the final scalar value for a repeated query parameter.
func LastQueryValue(c *gin.Context, name string) (string, bool) {
	if c == nil || c.Request == nil || c.Request.URL == nil {
		return "", false
	}
	values, present := c.Request.URL.Query()[name]
	if !present || len(values) == 0 {
		return "", false
	}
	return values[len(values)-1], true
}
