#!/usr/bin/env bash
# -----------------------------------------------------------------------------
# Hands-on drills for the "dangerous" Git commands and how to undo them.
# Each drill prints what it proves. Run in a scratch directory:
#     bash git-recovery-drills.sh /tmp/git-drills
# Non-interactive versions of interactive commands are used (GIT_SEQUENCE_EDITOR,
# bisect run) so the script is repeatable; the interactive form is in the comments.
# -----------------------------------------------------------------------------
set -euo pipefail

WORK="${1:-/tmp/git-drills}"
rm -rf "$WORK" && mkdir -p "$WORK" && cd "$WORK"
git init -q --bare origin.git
git clone -q origin.git repo 2>/dev/null && cd repo
git config user.name "Dev One"; git config user.email "dev1@acme-invest.example"
git config commit.gpgsign false
git switch -q -c main

commit() { echo "$2" >> "$1"; git add "$1"; git commit -q -m "$3"; }

commit README.md       "# order-service"                   "chore: initial commit"
commit Order.java       "record Order(String id) {}"        "feat(order): add Order record"
commit OrderService.java "class OrderService {}"            "feat(order): add OrderService"
commit fees.txt         "fee=0.10"                          "feat(fees): flat fee"
commit fees.txt         "fee=0.25"                          "feat(fees): raise fee"      # <- the "bad" commit for bisect
commit README.md        "docs"                              "docs: describe order lifecycle"
git push -q -u origin main

banner() { printf '\n=== %s ===\n' "$1"; }

# --- Drill 1: reset --hard "loses" commits; reflog brings them back ------------
banner "1. reset --hard + reflog"
before=$(git rev-parse HEAD)
git reset -q --hard HEAD~2                       # moves the branch ref back 2 commits, discards changes
echo "after reset:  $(git log --oneline -1)"
git reflog -5 --format='%h %gd %gs'              # every position HEAD has been at, local only
git reset -q --hard 'HEAD@{1}'                   # HEAD@{1} = where HEAD was one move ago
[ "$(git rev-parse HEAD)" = "$before" ] && echo "recovered via reflog"

# --- Drill 2: reset --soft / --mixed / --hard: what happens to the three trees --
banner "2. reset modes"
git reset -q --soft HEAD~1   ; echo "--soft : index still staged -> $(git diff --cached --name-only)"
git reset -q --mixed HEAD    ; echo "--mixed: now only in working tree -> $(git diff --name-only)"
git stash -q                 ; echo "stashed; changes left in working tree: $(git status --porcelain | wc -l)"
git stash pop -q             ; echo "stash popped: $(git diff --name-only)"
git commit -q -am "docs: describe order lifecycle"

# --- Drill 3: revert on a shared branch (safe), not reset ----------------------
banner "3. revert"
bad=$(git log --format=%h --grep='raise fee')
git revert --no-edit "$bad" >/dev/null           # new commit that applies the inverse patch
echo "fees.txt now: $(tr '\n' ' ' < fees.txt)   (history kept, nothing rewritten)"
git log --oneline -1

# --- Drill 4: cherry-pick a fix onto a release branch --------------------------
banner "4. cherry-pick -x"
git switch -q -c release/1.0 "$(git log --format=%H --grep='flat fee')"   # release cut before the fee change
git switch -q main
commit Order.java "// reject null orderId" "fix(order): reject null orderId"
fix=$(git rev-parse HEAD)
git switch -q release/1.0
git cherry-pick -x "$fix" >/dev/null             # -x appends "(cherry picked from commit <sha>)"
git log -1 --format='%s%n%b' | sed 's/^/  /'
# On conflict: fix files, git add, git cherry-pick --continue  (or --abort to give up)
git switch -q main

# --- Drill 5: interactive rebase (squash fixups) without an editor -------------
banner "5. rebase -i --autosquash"
git switch -q -c feature/ORD-200-cancel
commit Cancel.java "class CancelHandler {}"         "feat(order): cancel endpoint"
commit Cancel.java "// typo fixed"                  "fixup! feat(order): cancel endpoint"
commit Cancel.java "// review comment"              "fixup! feat(order): cancel endpoint"
echo "before: $(git rev-list --count main..HEAD) commits"
# Interactive: git rebase -i --autosquash main   (editor opens with fixups already placed)
GIT_SEQUENCE_EDITOR=: git rebase -q -i --autosquash main
echo "after:  $(git rev-list --count main..HEAD) commit -> $(git log --format=%s -1)"
echo "old tip still reachable as feature/ORD-200-cancel@{1}: $(git reflog -1 --format=%gs 'feature/ORD-200-cancel@{1}')"

# --- Drill 6: force-with-lease refuses to clobber a teammate's push ------------
banner "6. --force-with-lease"
git push -q -u origin feature/ORD-200-cancel
( cd .. && git clone -q origin.git teammate 2>/dev/null && cd teammate \
  && git config user.name "Dev Two" && git config user.email dev2@acme-invest.example \
  && git config commit.gpgsign false \
  && git switch -q feature/ORD-200-cancel && echo "// teammate" >> Cancel.java \
  && git commit -q -am "test(order): teammate adds a case" && git push -q )
git commit -q --amend -m "feat(order): cancel endpoint (amended)"       # local rewrite
if git push -q --force-with-lease origin feature/ORD-200-cancel 2>/dev/null; then
  echo "pushed (unexpected)"; else echo "rejected: remote moved since our last fetch, teammate's commit is safe"; fi
# Caveat: a plain 'git fetch' updates origin/feature/... and silently re-arms the lease.
# Safer: --force-with-lease=feature/ORD-200-cancel:<sha you last saw>, or add --force-if-includes.

# --- Drill 7: bisect run finds the commit that broke a check -------------------
banner "7. bisect run"
git switch -q main
bad=$(git log --format=%H --grep='describe order lifecycle' -1)       # a commit we know is broken
git bisect start "$bad" "$(git rev-list --max-parents=0 HEAD)" >/dev/null # bisect start <bad> <good>
# test script: exit 0 = good, 1 = bad, 125 = skip. Here "bad" means fee is 0.25.
git bisect run sh -c '! grep -qx "fee=0.25" fees.txt 2>/dev/null' >/dev/null
echo "first bad commit: $(git log -1 --format='%h %s' refs/bisect/bad)"
git bisect reset >/dev/null 2>&1

# --- Drill 8: worktree: hotfix without stashing your feature -------------------
banner "8. worktree"
git worktree add -q ../hotfix-wt -b hotfix/1.0.1 main
echo "worktrees:"; git worktree list | sed 's/^/  /'
git worktree remove ../hotfix-wt
git branch -q -D hotfix/1.0.1

# --- Drill 9: recover a deleted, never-merged branch ---------------------------
banner "9. deleted branch"
git switch -q -c spike/fx-cache && commit Fx.java "class FxCache {}" "spike: fx cache" && git switch -q main
tip=$(git rev-parse spike/fx-cache); git branch -q -D spike/fx-cache
echo "deleted; git printed its sha: ${tip:0:7}"
sha=$(git reflog --format='%H %gs' | awk '/spike: fx cache/{print $1; exit}')   # or: git fsck --lost-found
git branch spike/fx-cache "$sha" && echo "restored spike/fx-cache at ${sha:0:7}"

# --- Drill 10: tags -----------------------------------------------------------
banner "10. tags"
git tag -a v1.0.0 -m "order-service 1.0.0" main
git tag light-tag main                                   # lightweight: just a ref, no metadata
echo "annotated is a tag object: $(git cat-file -t v1.0.0); lightweight points at: $(git cat-file -t light-tag)"
git describe --tags main

banner "done"
