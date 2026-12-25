// Dotbook is a self-hosted bullet journal.
package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"dotbook/api"
	"dotbook/store"
	"dotbook/vault"
	"dotbook/web"
)

var version = "dev"

func env(name, fallback string) string {
	if v := os.Getenv(name); v != "" {
		return v
	}
	return fallback
}

func password() (string, error) {
	p := os.Getenv("DOTBOOK_PASSWORD")
	if file := os.Getenv("DOTBOOK_PASSWORD_FILE"); file != "" {
		b, err := os.ReadFile(file)
		if err != nil {
			return "", err
		}
		p = strings.TrimRight(string(b), "\r\n")
	}
	if len(p) < 10 {
		return "", errors.New("set DOTBOOK_PASSWORD or DOTBOOK_PASSWORD_FILE to a password of at least 10 characters")
	}
	return p, nil
}

func main() {
	if len(os.Args) > 1 {
		switch os.Args[1] {
		case "healthcheck":
			os.Exit(healthcheck())
		case "version":
			fmt.Println(version)
			return
		}
	}
	if err := run(); err != nil {
		slog.Error(err.Error())
		os.Exit(1)
	}
}

func run() error {
	pass, err := password()
	if err != nil {
		return err
	}
	st, err := store.Open(env("DOTBOOK_DATA", "/data"))
	if err != nil {
		return err
	}
	defer st.Close()

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	changed := func() {}
	if dir := os.Getenv("DOTBOOK_VAULT"); dir != "" {
		v := vault.New(dir, st.All)
		changed = v.Changed
		go v.Run(ctx)
		v.Changed()
	}
	go backups(ctx, st)

	srv := &http.Server{
		Addr:              env("DOTBOOK_ADDR", ":8080"),
		Handler:           api.New(st, pass, version, web.FS(), changed),
		ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout:       60 * time.Second,
		WriteTimeout:      90 * time.Second,
		IdleTimeout:       2 * time.Minute,
	}
	srv.RegisterOnShutdown(stop)
	go func() {
		<-ctx.Done()
		c, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		if srv.Shutdown(c) != nil {
			srv.Close() // held /api/wait requests: devices reconnect by themselves
		}
	}()
	slog.Info("dotbook is running", "version", version, "address", srv.Addr)
	if err := srv.ListenAndServe(); !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	return nil
}

func backups(ctx context.Context, st *store.Store) {
	for {
		if name, err := st.Backup(); err != nil {
			slog.Error("backup failed", "error", err)
		} else if name != "" {
			slog.Info("backup saved", "file", name)
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Hour):
		}
	}
}

func healthcheck() int {
	addr := env("DOTBOOK_ADDR", ":8080")
	if strings.HasPrefix(addr, ":") {
		addr = "127.0.0.1" + addr
	}
	c := http.Client{Timeout: 3 * time.Second}
	res, err := c.Get("http://" + addr + "/healthz")
	if err != nil || res.StatusCode != 200 {
		return 1
	}
	return 0
}
