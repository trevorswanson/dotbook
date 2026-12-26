package accounts

import (
	"database/sql"
	"errors"
)

// ProviderJoins tells whether someone new who signs in at the provider gets an account.
func (a *Accounts) ProviderJoins() bool {
	var v string
	a.db.QueryRow(`SELECT v FROM meta WHERE k='providerJoins'`).Scan(&v)
	return v == "yes"
}

func (a *Accounts) SetProviderJoins(on bool) error {
	_, err := a.db.Exec(`INSERT INTO meta VALUES('providerJoins',?) ON CONFLICT(k) DO UPDATE SET v=excluded.v`, map[bool]string{true: "yes", false: "no"}[on])
	return err
}

// ByIdentity finds the account that is linked to someone at the provider.
func (a *Accounts) ByIdentity(issuer, subject string) (Account, error) {
	var acc Account
	err := a.db.QueryRow(`SELECT `+accountColumns+` FROM identities n JOIN accounts a ON a.id=n.account WHERE n.issuer=? AND n.subject=?`, issuer, subject).
		Scan(acc.fields()...)
	if errors.Is(err, sql.ErrNoRows) {
		err = ErrNone
	}
	return acc, err
}

// Link lets someone at the provider sign in to an account. Each account and each person has one link at most.
func (a *Accounts) Link(account, issuer, subject string) error {
	res, err := a.db.Exec(`INSERT INTO identities VALUES(?,?,?) ON CONFLICT DO NOTHING`, issuer, subject, account)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrTaken
	}
	return nil
}

// Unlink leaves an account that has no password alone, because nobody could sign in to it any more.
func (a *Accounts) Unlink(account string) error {
	_, err := a.db.Exec(`DELETE FROM identities WHERE account=(SELECT id FROM accounts WHERE id=? AND secret<>'')`, account)
	return err
}

// JoinFromProvider makes an account without a password.
func (a *Accounts) JoinFromProvider(username, issuer, subject string) (Account, error) {
	acc := Account{ID: randomID(8), Username: CleanUsername(username), Linked: true, Room: defaultRoom, Journal: randomID(8)}
	if !usernameRe.MatchString(acc.Username) {
		return Account{}, ErrInvalid
	}
	tx, err := a.db.Begin()
	if err != nil {
		return Account{}, err
	}
	defer tx.Rollback()
	if acc, err = a.insert(tx, acc, "", ""); err != nil {
		return acc, err
	}
	if _, err := tx.Exec(`INSERT INTO identities VALUES(?,?,?)`, issuer, subject, acc.ID); err != nil {
		return acc, err
	}
	return acc, tx.Commit()
}
