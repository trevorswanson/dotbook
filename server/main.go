// Dotbook is a self-hosted bullet journal.
package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"dotbook/accounts"
	"dotbook/api"
	"dotbook/mail"
	"dotbook/sso"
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

// secret reads a variable, or the file that the variable with _FILE behind its name points to.
func secret(name string) (string, error) {
	if file := os.Getenv(name + "_FILE"); file != "" {
		b, err := os.ReadFile(file)
		return strings.TrimRight(string(b), "\r\n"), err
	}
	return os.Getenv(name), nil
}

func password() (string, error) {
	p, err := secret("DOTBOOK_PASSWORD")
	if err != nil {
		return "", err
	}
	if len(p) < 10 {
		return "", errors.New("set DOTBOOK_PASSWORD or DOTBOOK_PASSWORD_FILE to a password of at least 10 characters")
	}
	return p, nil
}

// address is where people open Dotbook. Links in mails and the way back from a sign-in provider need it: what a request
// says about it can be made up.
func address(why string) (string, error) {
	address := strings.TrimRight(os.Getenv("DOTBOOK_URL"), "/")
	if u, err := url.Parse(address); err != nil || u.Host == "" || u.Scheme != "https" && u.Scheme != "http" {
		return "", errors.New(why + " needs DOTBOOK_URL, the address where you open Dotbook, such as https://journal.example.com")
	}
	return address, nil
}

// addMail leaves mail off when there is no mail server.
func addMail(c *api.Config) error {
	server, err := secret("DOTBOOK_SMTP_URL")
	if err != nil || server == "" {
		return err
	}
	if c.URL, err = address("mail"); err != nil {
		return err
	}
	m, err := mail.New(server, os.Getenv("DOTBOOK_MAIL_FROM"))
	if err != nil {
		return err
	}
	c.Mail = m
	return nil
}

func addProvider(c *api.Config) error {
	issuer := os.Getenv("DOTBOOK_OIDC_ISSUER")
	if issuer == "" {
		return nil
	}
	id := os.Getenv("DOTBOOK_OIDC_CLIENT_ID")
	key, err := secret("DOTBOOK_OIDC_CLIENT_SECRET")
	if err != nil {
		return err
	}
	if id == "" || key == "" {
		return errors.New("DOTBOOK_OIDC_ISSUER needs DOTBOOK_OIDC_CLIENT_ID and DOTBOOK_OIDC_CLIENT_SECRET too")
	}
	if c.URL, err = address("signing in with OpenID Connect"); err != nil {
		return err
	}
	c.ProviderName = env("DOTBOOK_OIDC_NAME", "single sign-on")
	p := sso.New(issuer, id, key, c.URL+"/api/provider/callback")
	if c.ProviderGroup = os.Getenv("DOTBOOK_OIDC_GROUP"); c.ProviderGroup != "" {
		p.OnlyGroup(c.ProviderGroup, env("DOTBOOK_OIDC_GROUPS_CLAIM", "groups"))
	}
	c.Provider = p
	return nil
}

func main() {
	if len(os.Args) > 1 {
		switch os.Args[1] {
		case "healthcheck":
			os.Exit(healthcheck())
		case "reset":
			if err := reset(os.Args[2:]); err != nil {
				fmt.Fprintln(os.Stderr, err)
				os.Exit(1)
			}
			return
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

func dataDir() string { return env("DOTBOOK_DATA", "/data") }

func run() error {
	acc, err := accounts.Open(dataDir())
	if err != nil {
		return err
	}
	defer acc.Close()
	journals := accounts.NewJournals(dataDir())
	defer journals.Close()
	// The first journal stays open: it may be written as Markdown, and a database that can't be opened should show at start.
	first, done, err := journals.Use(accounts.FirstJournal)
	if err != nil {
		return err
	}
	defer done()
	if err := acc.Begin(first); err != nil {
		return err
	}
	pass := ""
	if _, unclaimed := acc.Unclaimed(); unclaimed {
		if pass, err = password(); err != nil {
			return err
		}
	}

	// Passkeys need the address too, and are left out without one.
	home, _ := address("")
	config := api.Config{URL: home, Accounts: acc, Journals: journals, Password: pass, Version: version, Web: web.FS()}
	if err := errors.Join(addMail(&config), addProvider(&config)); err != nil {
		return err
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	changed := func(string) {}
	if dir := os.Getenv("DOTBOOK_VAULT"); dir != "" {
		v := vault.New(dir, adminRecords(acc, journals))
		changed = func(journal string) {
			if admins, err := acc.AdminJournal(); err == nil && journal == admins {
				v.Changed()
			}
		}
		go v.Run(ctx)
		v.Changed()
	}
	config.Changed = changed
	go tidy(ctx, acc, journals)

	srv := &http.Server{
		Addr:              env("DOTBOOK_ADDR", ":8080"),
		Handler:           api.New(config),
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

// adminRecords reads the journal that is written as Markdown. An encrypted one has nothing that could be.
func adminRecords(acc *accounts.Accounts, journals *accounts.Journals) func() ([]store.Record, error) {
	return func() ([]store.Record, error) {
		id, err := acc.AdminJournal()
		if err != nil {
			return nil, err
		}
		st, done, err := journals.Use(id)
		if err != nil {
			return nil, err
		}
		defer done()
		if st.State().Sealed {
			return nil, nil
		}
		return st.All()
	}
}

const keepDeleted = 30 * 24 * time.Hour // so that a deletion can be undone, also from a device that was away

// tidy saves a daily copy of every database, and closes journals that nobody uses.
func tidy(ctx context.Context, acc *accounts.Accounts, journals *accounts.Journals) {
	const often = 5 * time.Minute
	for n := 0; ; n++ {
		if n%12 == 0 {
			backups(ctx, acc, journals)
			if err := acc.Tidy(); err != nil {
				slog.Error("could not remove old links", "error", err)
			}
			if err := acc.Sweep(journals); err != nil {
				slog.Error("could not delete a replaced journal", "error", err)
			}
		}
		journals.CloseIdle(time.Now())
		select {
		case <-ctx.Done():
			return
		case <-time.After(often):
		}
	}
}

func backups(ctx context.Context, acc *accounts.Accounts, journals *accounts.Journals) {
	saved := func(what, name string, err error) {
		if err != nil {
			slog.Error("backup failed", "of", what, "error", err)
		} else if name != "" {
			slog.Info("backup saved", "of", what, "file", name)
		}
	}
	name, err := acc.Backup()
	saved("accounts", name, err)
	ids, err := acc.Journals()
	if err != nil {
		slog.Error("backup failed", "error", err)
	}
	for _, id := range ids {
		if ctx.Err() != nil {
			return
		}
		st, done, err := journals.Use(id)
		if err != nil {
			slog.Error("could not open a journal", "journal", id, "error", err)
			continue
		}
		// Before the copy, so that the copy doesn't have them either.
		if n, err := st.Erase(time.Now().Add(-keepDeleted)); err != nil {
			slog.Error("could not erase what was deleted", "journal", id, "error", err)
		} else if n > 0 {
			slog.Info("erased what was deleted a month ago", "journal", id, "entries", n)
		}
		name, err := st.Backup()
		done()
		saved("journal "+id, name, err)
	}
}

// reset prints a code for someone who forgot their password. It works while the server runs.
func reset(args []string) error {
	if len(args) != 1 {
		return errors.New("usage: dotbook reset <username>")
	}
	acc, err := accounts.Open(dataDir())
	if err != nil {
		return err
	}
	defer acc.Close()
	code, err := acc.ResetCode(args[0], accounts.CodeLasts)
	if errors.Is(err, accounts.ErrNone) {
		return fmt.Errorf("there is no account named %q", args[0])
	}
	if err != nil {
		return err
	}
	fmt.Printf("Open this page of your server within an hour to choose a new password. It works once:\n\n  /reset#%s\n", code)
	return nil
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
