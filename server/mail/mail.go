// Package mail sends the few messages that Dotbook has: links to join, to confirm an address and to reset a password.
package mail

import (
	"context"
	"crypto/rand"
	"crypto/tls"
	"encoding/hex"
	"errors"
	"fmt"
	"mime"
	"net"
	netmail "net/mail"
	"net/smtp"
	"net/url"
	"regexp"
	"strings"
	"time"
)

const patience = 20 * time.Second

// Only plain addresses, so that nothing typed can add a header or a second recipient.
var addressRe = regexp.MustCompile(`^[A-Za-z0-9.!#$%&'*+/=?^_{|}~-]{1,64}@[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+$`)

// Clean returns an address in the form that is stored and compared.
func Clean(address string) (string, bool) {
	a := strings.ToLower(strings.TrimSpace(address))
	return a, len(a) <= 254 && addressRe.MatchString(a)
}

type Sender struct {
	host, address string
	tls           bool // from the start, rather than after asking for it
	user          *url.Userinfo
	from          *netmail.Address
}

// New reads smtp://user:password@host:587 or smtps://user:password@host:465.
func New(server, from string) (*Sender, error) {
	u, err := url.Parse(server)
	if err != nil {
		return nil, errors.New("DOTBOOK_SMTP_URL can't be read. Characters such as @ and / in the password have to be written as %40 and %2F") // without the password that is in it
	}
	s := &Sender{host: u.Hostname(), user: u.User, tls: u.Scheme == "smtps"}
	if u.Scheme != "smtp" && u.Scheme != "smtps" || s.host == "" {
		return nil, errors.New("DOTBOOK_SMTP_URL has to look like smtp://user:password@mail.example.com:587, or smtps:// for port 465")
	}
	port := u.Port()
	if port == "" {
		port = map[string]string{"smtp": "587", "smtps": "465"}[u.Scheme]
	}
	s.address = net.JoinHostPort(s.host, port)
	if s.from, err = netmail.ParseAddress(from); err != nil {
		return nil, fmt.Errorf("DOTBOOK_MAIL_FROM is not an address: %w", err)
	}
	return s, nil
}

func (s *Sender) message(to, subject, body string, now time.Time) []byte {
	id := make([]byte, 16)
	rand.Read(id)
	_, domain, _ := strings.Cut(s.from.Address, "@")
	head := []string{
		"From: " + s.from.String(),
		"To: <" + to + ">",
		"Subject: " + mime.QEncoding.Encode("utf-8", subject),
		"Date: " + now.Format(time.RFC1123Z),
		"Message-ID: <" + hex.EncodeToString(id) + "@" + domain + ">",
		"MIME-Version: 1.0",
		"Content-Type: text/plain; charset=utf-8",
		"Content-Transfer-Encoding: 8bit",
		"Auto-Submitted: auto-generated",
	}
	return []byte(strings.Join(head, "\r\n") + "\r\n\r\n" + strings.ReplaceAll(strings.TrimSpace(body), "\n", "\r\n") + "\r\n")
}

// Send returns once the mail server has taken the message.
func (s *Sender) Send(ctx context.Context, to, subject, body string) error {
	to, ok := Clean(to)
	if !ok {
		return errors.New("not an address")
	}
	ctx, cancel := context.WithTimeout(ctx, patience)
	defer cancel()
	conn, err := (&net.Dialer{}).DialContext(ctx, "tcp", s.address)
	if err != nil {
		return err
	}
	defer conn.Close()
	deadline, _ := ctx.Deadline()
	conn.SetDeadline(deadline)
	secure := &tls.Config{ServerName: s.host}
	if s.tls {
		conn = tls.Client(conn, secure)
	}
	c, err := smtp.NewClient(conn, s.host)
	if err != nil {
		return err
	}
	defer c.Close()
	if ok, _ := c.Extension("STARTTLS"); ok && !s.tls {
		if err := c.StartTLS(secure); err != nil {
			return err
		}
	}
	if s.user != nil {
		password, _ := s.user.Password()
		// PlainAuth refuses to send the password over a connection that isn't encrypted.
		if err := c.Auth(smtp.PlainAuth("", s.user.Username(), password, s.host)); err != nil {
			return err
		}
	}
	if err := c.Mail(s.from.Address); err != nil {
		return err
	}
	if err := c.Rcpt(to); err != nil {
		return err
	}
	w, err := c.Data()
	if err != nil {
		return err
	}
	if _, err := w.Write(s.message(to, subject, body, time.Now())); err != nil {
		return err
	}
	if err := w.Close(); err != nil {
		return err
	}
	c.Quit() // the message has been taken, whatever the answer to this is
	return nil
}
