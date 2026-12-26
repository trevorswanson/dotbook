package mail

import (
	"bufio"
	"context"
	"net"
	"strings"
	"testing"
)

func TestClean(t *testing.T) {
	for in, want := range map[string]string{" Robin@Example.com ": "robin@example.com", "a.b+c@mail.example.co": "a.b+c@mail.example.co"} {
		if got, ok := Clean(in); !ok || got != want {
			t.Error(in, got, ok)
		}
	}
	for _, in := range []string{"", "robin", "robin@localhost", "Robin <robin@example.com>", "a@b.c\r\nBcc: x@y.z", "a@b.c,x@y.z", "a b@c.d", strings.Repeat("a", 65) + "@b.c"} {
		if _, ok := Clean(in); ok {
			t.Errorf("%q passes", in)
		}
	}
}

func TestNew(t *testing.T) {
	for _, in := range []string{"", "mail.example.com:587", "https://mail.example.com", "smtp://"} {
		if _, err := New(in, "a@b.c"); err == nil {
			t.Error(in, "passes")
		}
	}
	if _, err := New("smtp://u:se%cret@mail.example.com", "a@b.c"); err == nil || strings.Contains(err.Error(), "cret") {
		t.Error("the error shows the password:", err)
	}
	if s, err := New("smtps://u:p%40ss@mail.example.com", "Dotbook <dotbook@example.com>"); err != nil || s.address != "mail.example.com:465" || !s.tls {
		t.Error(s, err)
	}
}

// receive plays a mail server for one message.
func receive(t *testing.T) (address string, got chan string) {
	t.Helper()
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	got = make(chan string, 1)
	go func() {
		c, err := l.Accept()
		if err != nil {
			return
		}
		defer c.Close()
		say := func(s string) { c.Write([]byte(s + "\r\n")) }
		say("220 test")
		var all strings.Builder
		data := false
		for in := bufio.NewScanner(c); in.Scan(); {
			line := in.Text()
			all.WriteString(line + "\n")
			switch {
			case data && line == ".":
				data = false
				got <- all.String()
				say("250 ok")
			case data:
			case line == "DATA":
				data = true
				say("354 go on")
			case line == "QUIT":
				say("221 bye")
				return
			default:
				say("250 ok")
			}
		}
	}()
	return l.Addr().String(), got
}

func TestSend(t *testing.T) {
	address, got := receive(t)
	s, err := New("smtp://"+address, "Dotbook <dotbook@example.com>")
	if err != nil {
		t.Fatal(err)
	}
	if err := s.Send(context.Background(), "robin@example.com", "Hallo é", "Line one\n\n.\nhttps://example.com/reset#abc\n"); err != nil {
		t.Fatal(err)
	}
	text := <-got
	for _, want := range []string{"MAIL FROM:<dotbook@example.com>", "RCPT TO:<robin@example.com>", `From: "Dotbook" <dotbook@example.com>`, "Subject: =?utf-8?q?", "\nhttps://example.com/reset#abc\n", "\n..\n"} {
		if !strings.Contains(text, want) {
			t.Errorf("no %q in\n%s", want, text)
		}
	}
}

func TestNoPasswordOverAnOpenConnection(t *testing.T) {
	// Go makes an exception for localhost, so this uses another name for it.
	s, err := New("smtp://u:secret@mail.example.com:25", "a@b.c")
	if err != nil {
		t.Fatal(err)
	}
	var got chan string
	s.address, got = receive(t)
	if err := s.Send(context.Background(), "robin@example.com", "Hi", "Hi"); err == nil {
		t.Fatal("it was sent", <-got)
	}
}
