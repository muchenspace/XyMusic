package httpserver

import (
	"compress/gzip"
	"io"
	"net/http"
	"strconv"
	"strings"
	"sync"

	"github.com/gin-gonic/gin"
)

var jsonCompressorPool = sync.Pool{
	New: func() any {
		writer, _ := gzip.NewWriterLevel(io.Discard, gzip.BestSpeed)
		return writer
	},
}

const minimumJSONCompressionSize = 1024

// GzipJSON compresses JSON responses when the client advertises gzip. Admin
// list pages can contain thousands of rows, so this reduces transfer time and
// keeps large-library pagination usable without changing the response schema.
// Streaming/audio/SSE responses are deliberately left untouched.
func GzipJSON() gin.HandlerFunc {
	return func(c *gin.Context) {
		if c.Request.Method == http.MethodHead || c.GetHeader("Range") != "" || !AcceptsGzip(c.Request) {
			c.Next()
			return
		}
		writer := &gzipJSONWriter{ResponseWriter: c.Writer}
		c.Writer = writer
		defer writer.close()
		c.Next()
	}
}

type gzipJSONWriter struct {
	gin.ResponseWriter
	gzipWriter *gzip.Writer
	buffer     []byte
	bypass     bool
}

func (writer *gzipJSONWriter) Write(value []byte) (int, error) {
	if writer.gzipWriter != nil {
		return writer.gzipWriter.Write(value)
	}
	if writer.bypass || writer.ResponseWriter.Written() {
		return writer.ResponseWriter.Write(value)
	}
	if !writer.shouldCompress() {
		writer.bypass = true
		return writer.ResponseWriter.Write(value)
	}
	if len(writer.buffer) == 0 && len(value) >= minimumJSONCompressionSize {
		writer.start()
		return writer.gzipWriter.Write(value)
	}
	if len(writer.buffer)+len(value) < minimumJSONCompressionSize {
		writer.buffer = append(writer.buffer, value...)
		return len(value), nil
	}
	writer.start()
	if len(writer.buffer) > 0 {
		if _, err := writer.gzipWriter.Write(writer.buffer); err != nil {
			writer.buffer = nil
			return 0, err
		}
		writer.buffer = nil
	}
	return writer.gzipWriter.Write(value)
}

func (writer *gzipJSONWriter) WriteString(value string) (int, error) {
	return writer.Write([]byte(value))
}

func (writer *gzipJSONWriter) Flush() {
	if writer.gzipWriter != nil {
		_ = writer.gzipWriter.Flush()
	} else if len(writer.buffer) > 0 {
		writer.bypass = true
		_, _ = writer.ResponseWriter.Write(writer.buffer)
		writer.buffer = nil
	} else {
		writer.bypass = true
	}
	writer.ResponseWriter.Flush()
}

func (writer *gzipJSONWriter) close() {
	if writer.gzipWriter != nil {
		_ = writer.gzipWriter.Close()
		writer.gzipWriter.Reset(io.Discard)
		jsonCompressorPool.Put(writer.gzipWriter)
		writer.gzipWriter = nil
		return
	}
	if len(writer.buffer) > 0 {
		_, _ = writer.ResponseWriter.Write(writer.buffer)
		writer.buffer = nil
	}
}

func (writer *gzipJSONWriter) start() {
	header := writer.Header()
	header.Del("Content-Length")
	header.Set("Content-Encoding", "gzip")
	appendVary(header, "Accept-Encoding")
	writer.gzipWriter = jsonCompressorPool.Get().(*gzip.Writer)
	writer.gzipWriter.Reset(writer.ResponseWriter)
}

func (writer *gzipJSONWriter) shouldCompress() bool {
	status := writer.Status()
	if status == http.StatusNoContent || status == http.StatusNotModified || status == http.StatusPartialContent {
		return false
	}
	header := writer.Header()
	if header.Get("Content-Encoding") != "" {
		return false
	}
	contentType, _, _ := strings.Cut(header.Get("Content-Type"), ";")
	contentType = strings.TrimSpace(contentType)
	if !strings.EqualFold(contentType, "application/json") && !strings.EqualFold(contentType, "application/problem+json") {
		return false
	}
	for directive := range strings.SplitSeq(header.Get("Cache-Control"), ",") {
		if strings.EqualFold(strings.TrimSpace(directive), "no-transform") {
			return false
		}
	}
	return true
}

func AcceptsGzip(request *http.Request) bool {
	if request == nil {
		return false
	}
	for item := range strings.SplitSeq(request.Header.Get("Accept-Encoding"), ",") {
		encoding, parameters, _ := strings.Cut(item, ";")
		if !strings.EqualFold(strings.TrimSpace(encoding), "gzip") {
			continue
		}
		for parameter := range strings.SplitSeq(parameters, ";") {
			key, value, ok := strings.Cut(strings.TrimSpace(parameter), "=")
			if ok && strings.EqualFold(strings.TrimSpace(key), "q") {
				quality, err := strconv.ParseFloat(strings.TrimSpace(value), 64)
				return err == nil && quality > 0 && quality <= 1
			}
		}
		return true
	}
	return false
}

func appendVary(header http.Header, value string) {
	for _, existing := range header.Values("Vary") {
		for _, item := range strings.Split(existing, ",") {
			if strings.EqualFold(strings.TrimSpace(item), value) {
				return
			}
		}
	}
	header.Add("Vary", value)
}
