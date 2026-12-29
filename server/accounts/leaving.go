package accounts

import "time"

// leavesAfter is how long someone who deleted their account can take it back. The daily copies of accounts.db go back two
// weeks, so the last trace of an account is gone within a month.
const leavesAfter = 14 * 24 * time.Hour

// Leave signs an account out everywhere. Sweep erases it once the time is over. Not for the admin, because nobody could
// manage the server any more. It returns when that is.
func (a *Accounts) Leave(id string) (int64, error) {
	until := a.now().Add(leavesAfter).UnixMilli()
	tx, err := a.db.Begin()
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()
	res, err := tx.Exec(`UPDATE accounts SET leaves=? WHERE id=? AND admin=0`, until, id)
	if err != nil {
		return 0, err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return 0, ErrNone
	}
	for _, table := range []string{"devices", "codes", "addresses"} {
		if _, err := tx.Exec(`DELETE FROM `+table+` WHERE account=?`, id); err != nil {
			return 0, err
		}
	}
	return until, tx.Commit()
}

// Stay takes that back.
func (a *Accounts) Stay(id string) (Account, error) {
	if _, err := a.db.Exec(`UPDATE accounts SET leaves=0 WHERE id=?`, id); err != nil {
		return Account{}, err
	}
	return a.Get(id)
}

func (a *Accounts) removeLeft() error {
	ids, err := a.strings(`SELECT id FROM accounts WHERE leaves>0 AND leaves<=?`, a.now().UnixMilli())
	if err != nil {
		return err
	}
	for _, id := range ids {
		if err := a.Remove(id); err != nil {
			return err
		}
	}
	return nil
}
