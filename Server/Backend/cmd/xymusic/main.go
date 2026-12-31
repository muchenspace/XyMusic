package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"xymusic/server/internal/app"
	"xymusic/server/internal/config"
	"xymusic/server/internal/platform/configstore"
	"xymusic/server/internal/platform/database"
	"xymusic/server/internal/shared/runtimeinfo"
	"xymusic/server/internal/transport/httpserver"
)

const (
	applicationVersion     = "0.1.3"
	firstRunIPv4Host       = "0.0.0.0"
	firstRunIPv6Host       = "::"
	firstRunListenerPort   = 3000
	maximumRequestReadTime = 30 * time.Minute
)

func main() {
	os.Exit(run(os.Args[1:]))
}

func run(arguments []string) int {
	root, err := defaultRootDirectory()
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	flags := flag.NewFlagSet("xymusic", flag.ContinueOnError)
	flags.SetOutput(os.Stderr)
	if err := flags.Parse(arguments); errors.Is(err, flag.ErrHelp) {
		return 0
	} else if err != nil {
		return 2
	}
	remaining := flags.Args()
	command := "supervise"
	if len(remaining) > 0 {
		command = remaining[0]
		remaining = remaining[1:]
	}
	if len(remaining) != 0 || (command != "supervise" && command != "serve" && command != "worker" && command != "migrate") {
		fmt.Fprintln(os.Stderr, "usage: xymusic [supervise|serve|worker|migrate]")
		return 2
	}
	absRoot := root
	configurationPath := filepath.Join(absRoot, ".env")
	store := configstore.NewStore(configurationPath)
	if err := store.Recover(); err != nil {
		fmt.Fprintln(os.Stderr, "recover configuration:", err)
		return 1
	}
	logger := slog.New(slog.NewJSONHandler(os.Stdout, &slog.HandlerOptions{Level: slog.LevelInfo}))
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	switch command {
	case "supervise":
		return runSupervisorProcess(ctx, logger, configurationPath)
	case "worker":
		return runWorkerProcess(ctx, logger, absRoot, configurationPath)
	}
	cfg, err := store.Load()
	configured := err == nil
	if err != nil && !errors.Is(err, config.ErrNotConfigured) {
		fmt.Fprintln(os.Stderr, err)
		return 1
	}
	if command == "migrate" {
		if !configured {
			fmt.Fprintln(os.Stderr, config.ErrNotConfigured)
			return 1
		}
		resolved, err := (configstore.Paths{}).ResolveRuntime(cfg, absRoot)
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			return 1
		}
		return runMigrate(ctx, logger, resolved)
	}
	return runServer(ctx, logger, cfg, configured, absRoot, configurationPath)
}

func runMigrate(ctx context.Context, logger *slog.Logger, cfg config.Config) int {
	pool, err := database.Open(ctx, cfg.Database)
	if err != nil {
		logger.Error("database connection failed", "error", err)
		return 1
	}
	defer pool.Close()
	if err := database.RunMigrations(ctx, pool.Pool, cfg.Paths.MigrationsDirectory); err != nil {
		logger.Error("database migration failed", "error", err)
		return 1
	}
	logger.Info("database migrations completed")
	return 0
}

func runServer(
	ctx context.Context,
	logger *slog.Logger,
	raw config.Config,
	configured bool,
	root string,
	configurationPath string,
) int {
	processStartedAt := time.Now()
	listeners, cors, adminCORS, allowedHosts := firstRunHTTPDefaults()
	adminDirectory := filepath.Join(root, config.DefaultAdminWebDirectory)
	trustedProxies := []string(nil)
	environment := config.Development
	if configured {
		resolved, err := (configstore.Paths{}).ResolveRuntime(raw, root)
		if err != nil {
			logger.Error("resolve runtime configuration", "error", err)
			return 1
		}
		listeners = resolved.HTTP
		adminDirectory = resolved.Paths.AdminWebDirectory
		trustedProxies = append([]string(nil), resolved.HTTP.TrustedProxyAddresses...)
		environment = resolved.Environment
		cors = httpserver.PublicBearerCORSConfig()
		adminCORS = httpserver.AdminCORSConfig(resolved.HTTP.CORSAllowedOrigins)
		allowedHosts = nil
	}
	httpserver.SetMode(environment == config.Production)

	controlRuntime, err := app.NewControlRuntime(app.ControlRuntimeOptions{
		RootDirectory: root, ConfigurationPath: configurationPath, Configured: configured,
		AdminWebDirectory: adminDirectory, Listeners: listeners,
		CORS: cors, AdminCORS: &adminCORS, TrustedProxies: trustedProxies, AllowedHosts: allowedHosts,
		ApplicationVersion: applicationVersion, ProcessStartedAt: processStartedAt, Logger: logger,
	})
	if err != nil {
		var assemblyError *app.ControlRuntimeError
		if errors.As(err, &assemblyError) {
			logger.Error(assemblyError.Operation, "error", assemblyError.Err)
		} else {
			logger.Error("create control HTTP application", "error", err)
		}
		return 1
	}
	manager := controlRuntime.Manager
	handler := controlRuntime.Handler
	defer func() {
		closeContext, cancel := context.WithTimeout(context.Background(), 30*time.Second)
		defer cancel()
		if err := manager.Close(closeContext); err != nil {
			logger.Error("close application runtime", "error", err)
		}
	}()
	runtimeContext, cancelRuntime := context.WithCancel(ctx)
	var retryWG sync.WaitGroup
	defer func() {
		cancelRuntime()
		retryWG.Wait()
	}()
	if configured {
		bootstrapContext, cancelBootstrap := context.WithTimeout(runtimeContext, managedRuntimeInitializationTimeout)
		err := manager.Initialize(bootstrapContext, raw, runtimeinfo.SourceManaged)
		cancelBootstrap()
		if err != nil {
			logger.Error("runtime initialization failed; control listener remains available", "error", err)
			if runtimeContext.Err() == nil {
				retryWG.Add(1)
				go func() {
					defer retryWG.Done()
					retryManagedRuntime(runtimeContext, manager, raw, logger)
				}()
			}
		}
	}

	type listenerSpec struct {
		network string
		host    string
		port    int
	}
	specs := []listenerSpec{
		{network: "tcp4", host: listeners.IPv4Host, port: listeners.IPv4Port},
		{network: "tcp6", host: listeners.IPv6Host, port: listeners.IPv6Port},
	}
	servers := make([]*http.Server, 0, len(specs))
	networkListeners := make([]net.Listener, 0, len(specs))
	for _, spec := range specs {
		address := net.JoinHostPort(spec.host, strconv.Itoa(spec.port))
		listener, err := (&net.ListenConfig{}).Listen(ctx, spec.network, address)
		if err != nil {
			if spec.network == "tcp6" && spec.host == firstRunIPv6Host && len(networkListeners) > 0 && isIPv6Unavailable(err) {
				logger.Warn("IPv6 listener unavailable; continuing with IPv4 listener only", "address", address, "error", err)
				continue
			}
			for _, opened := range networkListeners {
				_ = opened.Close()
			}
			logger.Error("open HTTP listener", "network", spec.network, "address", address, "error", err)
			return 1
		}
		networkListeners = append(networkListeners, listener)
		servers = append(servers, &http.Server{
			Addr:              address,
			Handler:           handler,
			ReadHeaderTimeout: 10 * time.Second,
			ReadTimeout:       maximumRequestReadTime,
			IdleTimeout:       2 * time.Minute,
			MaxHeaderBytes:    1 << 20,
		})
	}
	serveErrors := make(chan error, len(servers))
	for index, server := range servers {
		listener := networkListeners[index]
		go func(server *http.Server, listener net.Listener, network string) {
			logger.Info("server started", "network", network, "address", server.Addr, "environment", environment, "configured", configured)
			serveErrors <- server.Serve(listener)
		}(server, listener, specs[index].network)
	}

	select {
	case err := <-serveErrors:
		if !errors.Is(err, http.ErrServerClosed) {
			logger.Error("server stopped unexpectedly", "error", err)
			for _, server := range servers {
				_ = server.Close()
			}
			return 1
		}
		return 0
	case <-ctx.Done():
		shutdownContext, cancel := context.WithTimeout(context.Background(), 20*time.Second)
		defer cancel()
		for _, server := range servers {
			if err := server.Shutdown(shutdownContext); err != nil {
				logger.Error("graceful shutdown failed", "address", server.Addr, "error", err)
				_ = server.Close()
				return 1
			}
		}
		logger.Info("server stopped")
		return 0
	}
}

func firstRunHTTPDefaults() (config.HTTP, httpserver.CORSConfig, httpserver.CORSConfig, []string) {
	return config.HTTP{
		IPv4Host: firstRunIPv4Host,
		IPv4Port: firstRunListenerPort,
		IPv6Host: firstRunIPv6Host,
		IPv6Port: firstRunListenerPort,
	}, httpserver.PublicBearerCORSConfig(), httpserver.AdminCORSConfig(nil), nil
}

func isIPv6Unavailable(err error) bool {
	if errors.Is(err, syscall.EAFNOSUPPORT) {
		return true
	}
	lower := strings.ToLower(err.Error())
	return strings.Contains(lower, "address family not supported") ||
		strings.Contains(lower, "protocol not supported")
}

func defaultRootDirectory() (string, error) {
	executable, err := os.Executable()
	if err != nil {
		return "", fmt.Errorf("locate executable: %w", err)
	}
	return filepath.Dir(executable), nil
}
