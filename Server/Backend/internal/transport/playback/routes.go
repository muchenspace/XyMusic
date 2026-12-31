package playbackhttp

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"net/http"
	"path/filepath"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/google/uuid"

	"xymusic/server/internal/modules/playback"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/transport/httpserver"
)

type UserContext interface {
	CurrentUserID(c *gin.Context) (string, error)
}

type Playback interface {
	CreateGrant(context.Context, string, string) (playback.Grant, error)
	ResolveSource(context.Context, string) (*playback.ResolvedAudioSource, error)
	StreamTTL() time.Duration
}

type TicketVerifier interface {
	Verify(string) (*playback.TicketClaims, error)
}

type Routes struct {
	service Playback
	signer  TicketVerifier
	userCtx UserContext
	opener  playback.AssetOpener
}

func NewRoutes(
	service Playback,
	signer TicketVerifier,
	userCtx UserContext,
	opener playback.AssetOpener,
) (*Routes, error) {
	if service == nil || signer == nil || userCtx == nil {
		return nil, errors.New("playback routes require service, signer, and userCtx")
	}
	if opener == nil {
		return nil, errors.New("playback asset opener is required")
	}
	return &Routes{
		service: service,
		signer:  signer,
		userCtx: userCtx,
		opener:  opener,
	}, nil
}

func (routes *Routes) Register(router gin.IRouter) {
	router.POST("/api/v1/tracks/:id/playback", httpserver.Handle(routes.createGrant))
	router.GET("/api/v1/playback/streams/:trackId", httpserver.Handle(routes.serveStream))
	router.HEAD("/api/v1/playback/streams/:trackId", httpserver.Handle(routes.serveStream))
}

func (routes *Routes) createGrant(c *gin.Context) error {
	trackID := c.Param("id")
	if _, err := uuid.Parse(trackID); err != nil {
		return apperror.NotFound("Track was not found")
	}

	var request map[string]json.RawMessage
	if err := httpserver.DecodeJSON(c, &request); err != nil {
		return err
	}
	if len(request) != 0 {
		return apperror.Validation("Playback grant requests do not accept quality or codec selectors")
	}

	userID, err := routes.userCtx.CurrentUserID(c)
	if err != nil {
		return err
	}

	grant, err := routes.service.CreateGrant(c.Request.Context(), userID, trackID)
	if err != nil {
		return err
	}

	c.JSON(http.StatusOK, describeGrant(grant))
	return nil
}

func (routes *Routes) serveStream(c *gin.Context) error {
	claims, err := routes.verifyStream(c)
	if err != nil {
		return err
	}

	source, err := routes.service.ResolveSource(c.Request.Context(), claims.TrackID)
	if err != nil {
		return err
	}

	file, _, modTime, err := routes.opener.Open(source.SourcePath)
	if err != nil {
		if errors.Is(err, fs.ErrNotExist) {
			return apperror.NotFound("Audio file was not found")
		}
		var openError *playback.AssetOpenError
		if errors.As(err, &openError) && openError.Operation == "stat" {
			return fmt.Errorf("stat audio file: %w", openError.Err)
		}
		return fmt.Errorf("open audio file: %w", err)
	}
	defer file.Close()

	format := playback.SourceFormatForPath(source.SourcePath)
	if format.MimeType != "" {
		c.Header("Content-Type", format.MimeType)
	}
	c.Header("Accept-Ranges", "bytes")
	c.Header("Cache-Control", fmt.Sprintf("private, max-age=%d", max(1, int(routes.service.StreamTTL()/time.Second))))
	if source.ChecksumSHA256 != "" {
		c.Header("ETag", fmt.Sprintf(`"%s"`, source.ChecksumSHA256))
	}
	http.ServeContent(c.Writer, c.Request, filepath.Base(source.SourcePath), modTime, file)
	return nil
}

func (routes *Routes) verifyStream(c *gin.Context) (*playback.TicketClaims, error) {
	trackID := c.Param("trackId")
	if _, err := uuid.Parse(trackID); err != nil {
		return nil, apperror.NotFound("Playback stream was not found")
	}
	ticket := c.Query("ticket")
	if ticket == "" {
		return nil, playback.ErrInvalidTicket
	}
	claims, err := routes.signer.Verify(ticket)
	if err != nil {
		return nil, err
	}
	if claims.TrackID != trackID {
		return nil, playback.ErrInvalidTicket
	}
	return claims, nil
}
