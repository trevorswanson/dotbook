// Package sso signs people in at an OpenID Connect provider, such as Authentik, Authelia, Keycloak or Google.
package sso

import (
	"context"
	"errors"
	"fmt"
	"net/http"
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
	var claims struct {
		Username string `json:"preferred_username"`
		Email    string `json:"email"`
	}
	if err := id.Claims(&claims); err != nil {
		return Person{}, err
	}
	if claims.Username == "" {
		claims.Username = claims.Email
	}
	name, _, _ := strings.Cut(claims.Username, "@")
	return Person{Issuer: id.Issuer, Subject: id.Subject, Username: name}, nil
}
