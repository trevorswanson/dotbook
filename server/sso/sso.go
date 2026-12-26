// Package sso signs people in at an OpenID Connect provider, such as Authentik, Authelia, Keycloak or Google.
package sso

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"slices"
	"strings"
	"sync"
	"time"

	"github.com/coreos/go-oidc/v3/oidc"
	"golang.org/x/oauth2"
)

const patience = 15 * time.Second

type Provider struct {
	issuer string
	config oauth2.Config
	client *http.Client
	// group is one that people have to be in, by the name in the claim. Empty lets everyone in who has an account there.
	group, claim string

	mu    sync.Mutex
	found *oidc.Provider
}

// Person is who the provider says signed in. Only the subject identifies them: a name or email address can move to someone else.
type Person struct {
	Issuer, Subject string
	Username        string // a suggestion
}

func New(issuer, id, secret, callback string) *Provider {
	return &Provider{issuer: issuer, client: &http.Client{Timeout: patience},
		config: oauth2.Config{ClientID: id, ClientSecret: secret, RedirectURL: callback, Scopes: []string{oidc.ScopeOpenID, "profile"}}}
}

// ErrNotMember is for someone who signed in, but isn't in the group.
var ErrNotMember = errors.New("not in the group")

// OnlyGroup lets nobody in who isn't in a group at the provider.
func (p *Provider) OnlyGroup(group, claim string) { p.group, p.claim = group, claim }

// discover asks the provider for its addresses the first time they are needed, so that the server starts without it.
func (p *Provider) discover(ctx context.Context) (*oidc.Provider, oauth2.Config, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.found == nil {
		// The keys are fetched again later with this context, so it must not be the request's.
		found, err := oidc.NewProvider(oidc.ClientContext(context.WithoutCancel(ctx), p.client), p.issuer)
		if err != nil {
			return nil, oauth2.Config{}, fmt.Errorf("ask the sign-in provider for its settings: %w", err)
		}
		p.found = found
	}
	c := p.config
	c.Endpoint = p.found.Endpoint()
	// Some send the groups only with a scope of their own. Others refuse a scope that they don't know.
	var offers struct {
		Scopes []string `json:"scopes_supported"`
	}
	if p.group != "" && p.found.Claims(&offers) == nil && slices.Contains(offers.Scopes, "groups") {
		c.Scopes = append(slices.Clone(c.Scopes), "groups")
	}
	return p.found, c, nil
}

// Start returns the page of the provider to open. The state, nonce and verifier belong to this one sign-in.
func (p *Provider) Start(ctx context.Context, state, nonce, verifier string) (string, error) {
	_, c, err := p.discover(ctx)
	if err != nil {
		return "", err
	}
	return c.AuthCodeURL(state, oidc.Nonce(nonce), oauth2.S256ChallengeOption(verifier)), nil
}

// Finish trades the code that the provider sent back for who signed in.
func (p *Provider) Finish(ctx context.Context, code, nonce, verifier string) (Person, error) {
	found, c, err := p.discover(ctx)
	if err != nil {
		return Person{}, err
	}
	ctx, cancel := context.WithTimeout(oidc.ClientContext(ctx, p.client), patience)
	defer cancel()
	token, err := c.Exchange(ctx, code, oauth2.VerifierOption(verifier))
	if err != nil {
		return Person{}, fmt.Errorf("trade the code: %w", err)
	}
	raw, ok := token.Extra("id_token").(string)
	if !ok {
		return Person{}, errors.New("the provider sent no id_token")
	}
	id, err := found.Verifier(&oidc.Config{ClientID: c.ClientID}).Verify(ctx, raw)
	if err != nil {
		return Person{}, fmt.Errorf("check the id_token: %w", err)
	}
	if id.Nonce != nonce {
		return Person{}, errors.New("the id_token is for another sign-in")
	}
	claims := map[string]any{}
	if err := id.Claims(&claims); err != nil {
		return Person{}, err
	}
	// Some keep the token small, and tell the rest only when they are asked.
	if (p.group != "" && claims[p.claim] == nil || claims["preferred_username"] == nil) && found.UserInfoEndpoint() != "" {
		if err := p.ask(ctx, found, token, id.Subject, claims); err != nil {
			if p.group != "" {
				return Person{}, err
			}
			slog.Warn("the sign-in provider didn't say more about someone", "error", err)
		}
	}
	if p.group != "" && !p.member(claims[p.claim]) {
		if claims[p.claim] == nil {
			slog.Warn("the sign-in provider sent no groups", "claim", p.claim)
		}
		return Person{}, ErrNotMember
	}
	username, _ := claims["preferred_username"].(string)
	if username == "" {
		username, _ = claims["email"].(string)
	}
	name, _, _ := strings.Cut(username, "@")
	return Person{Issuer: id.Issuer, Subject: id.Subject, Username: name}, nil
}

// ask adds what the provider's userinfo address says. What the signed token says goes first.
func (p *Provider) ask(ctx context.Context, found *oidc.Provider, token *oauth2.Token, subject string, claims map[string]any) error {
	info, err := found.UserInfo(ctx, oauth2.StaticTokenSource(token))
	if err != nil {
		return fmt.Errorf("ask who signed in: %w", err)
	}
	if info.Subject != subject {
		return errors.New("the provider answered about someone else")
	}
	more := map[string]any{}
	if err := info.Claims(&more); err != nil {
		return err
	}
	for k, v := range more {
		if claims[k] == nil {
			claims[k] = v
		}
	}
	return nil
}

// member looks for the group in a claim, which is a list, or one name. Keycloak can put a slash in front.
func (p *Provider) member(groups any) bool {
	is := func(g any) bool {
		name, ok := g.(string)
		return ok && (name == p.group || name == "/"+p.group)
	}
	if list, ok := groups.([]any); ok {
		return slices.ContainsFunc(list, is)
	}
	return is(groups)
}
