# Git internals and commands: enough theory that the commands stop being magic

Back to [README](README.md). Runnable drills: [`snippets/scripts/git-recovery-drills.sh`](snippets/scripts/git-recovery-drills.sh).

## 1. The model in five ideas

### 1.1 Objects: a content-addressed store

Everything Git keeps lives in `.git/objects`, addressed by the hash of its content
(SHA-1 by default; SHA-256 repositories exist but are not yet the norm). There are four object types:

| Object | Contains | Example in order-service |
|---|---|---|
| **blob** | file content only (no name, no permissions) | the bytes of `OrderService.java` |
| **tree** | a directory listing: name + mode + hash of a blob or sub-tree | `src/main/java/com/acme/invest/order/` |
| **commit** | hash of the root tree, parent commit hash(es), author, committer, message | "feat(order): add price band" |
| **tag** (annotated) | hash of the tagged object, tagger, date, message, optional signature | `v1.4.0` |

Consequences you can say in an interview:

- **Commits are snapshots, not diffs.** A diff is computed on demand by comparing two trees. (Packfiles
  store deltas on disk for space, but that is a storage detail, not the model.)
- **Identical content is stored once.** Renaming a file creates a new tree but reuses the blob.
- **History is tamper-evident.** A commit hash covers its tree and its parents, so changing anything in
  the past changes every hash after it. That is why "rewriting history" produces *new* commits and
  why everyone else notices.
- **Objects are immutable.** Nothing "edits" a commit; `--amend`, `rebase`, `cherry-pick` create new
  commits and move a pointer. The old commits are still there until garbage collection, which is why
  the reflog can rescue you.

```bash
git cat-file -t HEAD          # commit
git cat-file -p HEAD          # tree <sha>, parent <sha>, author..., message
git cat-file -p 'HEAD^{tree}' # the root directory listing
git rev-parse HEAD~2          # any revision expression -> a hash
```

### 1.2 Refs: names that point at commits

- A **branch** is a file (or packed entry) like `refs/heads/feature/ORD-142` containing one commit hash.
  Creating a branch costs 41 bytes; that is why branching in Git is cheap.
- A **remote-tracking branch** (`refs/remotes/origin/main`) is your local *memory* of where the remote
  branch was at your last `fetch`. It does not update by itself.
- A **tag** (`refs/tags/v1.4.0`) points at a tag object (annotated) or directly at a commit (lightweight).
  Releases use **annotated** tags: they record who tagged, when and why, and can be signed.
- Committing on a branch = write the new commit, then move the branch ref to it.

### 1.3 HEAD: where you are

`HEAD` normally contains `ref: refs/heads/<branch>` (a symbolic ref). Committing advances that branch.
If `HEAD` contains a commit hash directly you are in **detached HEAD** (after `git switch --detach`,
checking out a tag, or mid-rebase/bisect). Commits made there belong to no branch; they are reachable
only through the reflog until you create a branch for them (`git switch -c rescue`).

### 1.4 The three trees

| Tree | What it is | Moved by |
|---|---|---|
| **HEAD** | the last commit on the current branch | `commit`, `reset`, `switch` |
| **Index** (staging area) | the snapshot that the *next* commit will be | `add`, `restore --staged`, `reset` |
| **Working tree** | the files on disk you edit | your editor, `restore`, `switch`, `reset --hard` |

`git status` is literally two diffs: HEAD vs index ("changes to be committed") and index vs working tree
("changes not staged"). `git diff` = index vs working tree; `git diff --staged` = HEAD vs index.

The three `reset` modes are just "how many of the three trees do I move":

| Command | HEAD/branch | Index | Working tree | Typical use |
|---|---|---|---|---|
| `reset --soft X` | moves to X | unchanged | unchanged | redo the last N commits as one |
| `reset --mixed X` (default) | moves to X | reset to X | unchanged | unstage, keep the edits |
| `reset --hard X` | moves to X | reset to X | reset to X | throw everything away (dangerous) |

### 1.5 The reflog: your local undo history

Every time `HEAD` or a branch moves (commit, reset, rebase, merge, switch), Git appends an entry to the
reflog (`.git/logs/`). It is **local only**, never pushed, and entries expire (defaults: about 90 days for
reachable entries, 30 days for unreachable ones; configurable via `gc.reflogExpire*`). As long as the
entry exists, the commit it names can be recovered even after `reset --hard`, a botched rebase or a
deleted branch.

```bash
git reflog                       # HEAD's history: HEAD@{0}, HEAD@{1}, ...
git reflog show feature/ORD-142  # one branch's history
git reset --hard HEAD@{1}        # go back to where HEAD was one move ago
git branch rescue 'HEAD@{5}'     # or recover into a new branch without moving anything
```

What the reflog cannot save: changes that were **never committed or stashed** (a `reset --hard` over
uncommitted edits is gone; staged-but-uncommitted content may survive as dangling blobs, see `git fsck`).
Hence the habit: commit early (even `wip`), clean up history later.

## 2. Integrating work: merge vs rebase vs squash

Starting point: `feature/ORD-142` branched from `main` at B; `main` moved on to D.

```mermaid
gitGraph
  commit id: "A"
  commit id: "B"
  branch "feature/ORD-142"
  commit id: "F1"
  commit id: "F2"
  checkout main
  commit id: "C"
  commit id: "D"
```

### Merge (`git merge --no-ff feature/ORD-142`)

```mermaid
gitGraph
  commit id: "A"
  commit id: "B"
  branch "feature/ORD-142"
  commit id: "F1"
  commit id: "F2"
  checkout main
  commit id: "C"
  commit id: "D"
  merge "feature/ORD-142" id: "M (merge commit)"
```

- Creates merge commit M with two parents. No existing commit changes: **safe on shared branches**.
- History is true (shows parallel work) but busy. `git log --first-parent main` gives the clean
  "one entry per merged PR" view.
- Revert a whole feature with one command: `git revert -m 1 M`.
- **Fast-forward**: if `main` had not moved, Git just moves the pointer and no merge commit exists.
  `--no-ff` forces a merge commit so the feature stays visible as a unit (Git flow requires this).

### Rebase (`git rebase main` on the feature, then fast-forward)

```mermaid
gitGraph
  commit id: "A"
  commit id: "B"
  commit id: "C"
  commit id: "D"
  commit id: "F1'"
  commit id: "F2'"
```

- Replays F1, F2 on top of D as **new** commits F1', F2' (new hashes). Linear history, easy to bisect and read.
- Rewrites history: **never rebase commits other people have based work on.** Rebasing *your own*
  unmerged branch onto the latest base is fine; afterwards `git push --force-with-lease`.
- Conflicts are resolved commit by commit (possibly the same conflict several times; `git rerere` helps).
- Each replayed commit should still build and pass tests, otherwise you have created broken commits
  that were never tested (bisect will trip on them).

### Squash merge (`git merge --squash` or the "Squash and merge" button)

```mermaid
gitGraph
  commit id: "A"
  commit id: "B"
  commit id: "C"
  commit id: "D"
  commit id: "S = F1+F2"
```

- One new commit with the combined change; the PR title becomes the message. `main` reads as one commit
  per PR, which pairs well with small PRs and Conventional Commit PR titles.
- Loses the fine-grained commits on the main line (they live on in the PR). The feature branch is not an
  ancestor of `main` afterwards, so `git branch -d` says "not fully merged" and **continuing to work on the
  same branch after a squash merge causes duplicate conflicts**: start a fresh branch.

### How to choose (and say it)

| Situation | Choice |
|---|---|
| Your private branch is behind its base | `rebase` onto the base (or merge the base in, if the team dislikes force-pushes) |
| Landing a short-lived PR on trunk | squash (or rebase-merge if every commit is meaningful and green) |
| Git flow: feature into develop, release/hotfix into main | `merge --no-ff` (the merge commits are the release markers) |
| A branch others have pulled | merge, never rebase |

The golden rule: **rewrite only what is still private.** Pick one strategy per repository and enforce it
in branch protection, because mixed strategies make history hard to read.

## 3. The everyday and the dangerous commands

### 3.1 Interactive rebase: clean up before review

```bash
git rebase -i origin/develop      # or: git rebase -i HEAD~5
# In the editor, per commit:
#   pick   keep as is          reword  change the message
#   edit   stop to amend       squash  meld into previous, combine messages
#   fixup  meld, drop message  drop    remove the commit
#   (lines can be reordered)
git commit --fixup=<sha>          # while addressing review comments...
git rebase -i --autosquash origin/develop   # ...then fixups are placed and squashed automatically
git rebase --update-refs ...      # Git 2.38+: also moves other branches stacked on the rewritten ones
git rebase --abort                # bail out, everything back as it was
```

### 3.2 Cherry-pick: copy one commit

```bash
git switch release/1.4.0
git cherry-pick -x 3f2c9a1        # -x records "(cherry picked from commit 3f2c9a1)" for traceability
git cherry-pick A..B              # a range (A excluded)
git cherry-pick --continue | --abort
```

Use it to backport a fix to a release or hotfix branch. Do not use it as a branching strategy: the same
change then exists as two different commits, which merge "cleanly" until it does not, and nothing in
history says they are the same (except the `-x` trailer).

### 3.3 Revert vs reset

| | `git revert <sha>` | `git reset <sha>` |
|---|---|---|
| What it does | **new** commit applying the inverse change | moves the branch pointer back |
| History | kept, append-only | rewritten (commits disappear from the branch) |
| Safe on shared branches | **yes** | no (needs a force push, breaks everyone else) |
| Audit trail | shows what was undone and why | none on the remote |
| Typical use | undo a bad change on `main`/`develop` | fix your own local, unpushed mistakes |

Reverting a merge: `git revert -m 1 <merge-sha>` (keep parent 1 = the mainline). Gotcha: if the feature
is later fixed and merged again, Git thinks those commits are already merged; you must **revert the
revert** first, then add the fix.

### 3.4 Stash

```bash
git stash push -m "wip: price band"   # saves index + working tree, cleans both
git stash push -u                     # also untracked files (new files are NOT stashed by default)
git stash list
git stash pop                         # apply and drop (keeps the entry if it conflicts)
git stash apply stash@{1}             # apply, keep the entry
git stash branch rescue stash@{0}     # new branch from where the stash was made, then apply
```

Stash is a short-term pocket, not storage. For anything longer, commit `wip` on a branch or use a worktree.

### 3.5 Bisect: binary search for the commit that broke something

```bash
git bisect start
git bisect bad                 # current commit is broken
git bisect good v1.3.0         # this one was fine
# Git checks out the midpoint; test, then mark: git bisect good | bad | skip  (about log2(n) steps)
git bisect run ./mvnw -q -Dtest=FeeCalculatorTest test   # automate: exit 0 good, 1-127 bad, 125 skip
git bisect reset
```

Works only if most commits build and pass: one more argument for small green commits and against
squashing a broken history into `main`.

### 3.6 Worktrees: two branches checked out at once

```bash
git worktree add ../order-service-hotfix -b hotfix/1.4.1 v1.4.0
# fix, test, push from that directory while your feature stays untouched in the original
git worktree list
git worktree remove ../order-service-hotfix
```

Better than stashing for an urgent hotfix, and the natural way to run several AI coding agents on
separate branches of one repository without them overwriting each other's files.

### 3.7 Tags

```bash
git tag -a v1.4.0 -m "order-service 1.4.0"   # annotated (use for releases); -s to sign
git push origin v1.4.0                        # tags are NOT pushed by a plain git push
git push --follow-tags                        # pushes annotated tags reachable from pushed commits
git describe --tags                           # v1.4.0-3-g1a2b3c4: 3 commits after v1.4.0
git tag -d v1.4.0 && git push origin :refs/tags/v1.4.0   # deleting a published tag: avoid; protect tags instead
```

### 3.8 Resolving conflicts

1. `git status` lists the conflicted files. In each file: `<<<<<<< ours`, `=======`, `>>>>>>> theirs`.
   Set `git config --global merge.conflictStyle zdiff3` to also see the **common ancestor**, which is what
   tells you what each side actually changed.
2. Understand both intentions, do not just pick a side. For a business rule (e.g. a fee calculation
   changed on both sides) talk to the other author.
3. `git checkout --ours|--theirs <file>` takes one side wholesale. **During a rebase they are swapped**:
   "ours" is the branch you are rebasing onto, "theirs" is your commit being replayed.
4. Generated or lock-like files: regenerate them, do not hand-merge.
5. `git add <file>`, then `git merge --continue` / `git rebase --continue`. **Build and run the tests**: a
   textually clean merge can still be semantically broken (both sides renamed a method differently).
6. `git rerere` (`git config rerere.enabled true`) records resolutions and reapplies them next time.

Prevention beats resolution: small PRs, short-lived branches, frequent integration.

### 3.9 Force push, safely

- `git push --force` overwrites the remote branch with whatever you have. If a teammate pushed in between,
  their commits vanish from the branch.
- `git push --force-with-lease` overwrites **only if** the remote branch is still where your
  `origin/<branch>` says it was. Otherwise it is rejected.
- Caveat: a background `git fetch` (IDEs do this) updates `origin/<branch>` and silently re-arms the
  lease. Stronger: `--force-with-lease=<branch>:<expected-sha>` or add `--force-if-includes` (Git 2.30+),
  which also checks that the remote tip was integrated locally.
- On protected branches force push is blocked anyway. Only ever force-push your own feature branch.

### 3.10 Recovering lost work

| Situation | Recovery |
|---|---|
| `reset --hard` too far | `git reflog`, then `git reset --hard HEAD@{n}` |
| Bad rebase / amend | `git reset --hard ORIG_HEAD` (set by rebase/merge/reset) or the reflog of the branch |
| Deleted an unmerged branch | the deletion message prints the sha; otherwise `git reflog`; then `git branch <name> <sha>` |
| Commits made on a detached HEAD | `git reflog`, then `git switch -c <name> <sha>` |
| Dropped a stash | `git fsck --unreachable \| grep commit` then inspect with `git show` |
| Force-pushed over a teammate | their local clone or the reflog of whoever had it; the hosting platform's event log may show the old sha |
| Uncommitted edits wiped by `reset --hard` / `checkout -- .` | Gone (IDE local history may help). Commit early. |

## 4. Cheat sheet

| Goal | Command |
|---|---|
| New branch from up-to-date develop | `git fetch && git switch -c feature/ORD-142 origin/develop` |
| What changed | `git status`, `git diff`, `git diff --staged` |
| Stage parts of a file | `git add -p` |
| Unstage / discard edits in a file | `git restore --staged f` / `git restore f` |
| Amend last commit (unpushed) | `git commit --amend` (`--no-edit` keeps the message) |
| Undo last commit, keep changes staged | `git reset --soft HEAD~1` |
| Update branch with base | `git fetch && git rebase origin/develop` |
| Clean up branch before PR | `git rebase -i --autosquash origin/develop` |
| Push rewritten own branch | `git push --force-with-lease` |
| Undo a pushed commit | `git revert <sha>` (merge: `-m 1`) |
| Backport a fix | `git cherry-pick -x <sha>` |
| Find a regression | `git bisect start; git bisect run <test>` |
| Who changed this line and why | `git blame -w -C <file>`, then `git show <sha>`; `git log -L 10,30:File.java` |
| Search history for a string | `git log -S 'priceBand' --oneline` (pickaxe) |
| Readable graph | `git log --graph --oneline --decorate --all` |
| Only merged PRs on main | `git log --first-parent --oneline main` |
| Is X contained in Y | `git merge-base --is-ancestor X Y` / `git branch --contains X` / `git tag --contains X` |
| Hotfix without touching current work | `git worktree add ../hf -b hotfix/1.4.1 v1.4.0` |
| Recover anything | `git reflog` |
| Clean untracked files (careful) | `git clean -nd` (dry run), then `git clean -fd` |
| Prune deleted remote branches | `git fetch --prune` |

Useful config:

```bash
git config --global pull.rebase true            # rebase local commits on pull, no "merge origin/x" noise
git config --global rebase.autoStash true
git config --global rebase.updateRefs true      # stacked branches follow along
git config --global merge.conflictStyle zdiff3
git config --global rerere.enabled true
git config --global fetch.prune true
git config --global push.autoSetupRemote true   # first push creates the upstream
git config --global init.defaultBranch main
```
