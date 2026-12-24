package admintagscraping

import (
	"net/url"
	"strings"
)

var allowedArtworkHosts = []string{
	"music.126.net", "126.net", "127.net", "netease.com",
	"y.qq.com", "qq.com", "gtimg.cn",
	"kugou.com", "kgimg.com",
}

type UpstreamPolicyError struct{ Message string }

func (err *UpstreamPolicyError) Error() string { return err.Message }

func ValidateArtworkURL(parsed *url.URL) error {
	if parsed == nil || (parsed.Scheme != "http" && parsed.Scheme != "https") || !allowedHost(parsed.Hostname(), allowedArtworkHosts) {
		return &UpstreamPolicyError{Message: "artwork URL is untrusted"}
	}
	return nil
}

func allowedHost(hostname string, allowed []string) bool {
	hostname = strings.ToLower(strings.TrimSuffix(hostname, "."))
	for _, domain := range allowed {
		if hostname == domain || strings.HasSuffix(hostname, "."+domain) {
			return true
		}
	}
	return false
}
