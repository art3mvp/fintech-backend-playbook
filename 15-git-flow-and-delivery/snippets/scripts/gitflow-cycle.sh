#!/usr/bin/env bash
# -----------------------------------------------------------------------------
# A complete Git flow cycle for Acme Invest's order-service, using PLAIN git
# (no git-flow extension), so you can explain every step out loud.
#
#   main     : only released code; every commit on it is a tagged release
#   develop  : integration branch for the next release
#   feature/*: branched from develop, merged back into develop
#   release/*: branched from develop, stabilised, merged into main AND develop
#   hotfix/* : branched from main, merged into main AND develop (or the open release)
#
# Run it in an empty scratch directory:   bash gitflow-cycle.sh /tmp/gitflow-demo
# It creates a local bare "origin" so that push/pull commands are real.
# The git-flow AVH/next extension equivalents are shown in comments ("git flow ...").
# -----------------------------------------------------------------------------
set -euo pipefail

WORK="${1:-/tmp/gitflow-demo}"
rm -rf "$WORK" && mkdir -p "$WORK" && cd "$WORK"

git init -q --bare origin.git                      # stand-in for the remote (GitHub/GitLab)
git clone -q origin.git order-service 2>/dev/null
cd order-service
git config user.name  "Dev One"
git config user.email "dev1@acme-invest.example"
git config commit.gpgsign false
git config pull.rebase true                       # keep local feature history linear on pull

# --- 0. Bootstrap: main + develop -------------------------------------------
git switch -q -c main
echo "order-service" > README.md
echo "1.0.0" > VERSION
git add . && git commit -q -m "chore: initial commit"
git tag -a v1.0.0 -m "order-service 1.0.0"         # annotated tag: has author, date, message
git push -q -u origin main --follow-tags            # --follow-tags pushes annotated tags reachable from main

git switch -q -c develop                            # git flow init
git push -q -u origin develop

# --- 1. Feature: limit-order price-band validation ---------------------------
git switch -q -c feature/ORD-142-limit-price-band develop   # git flow feature start ORD-142-limit-price-band
mkdir -p src
echo "class PriceBandValidator {}"           > src/PriceBandValidator.java
git add . && git commit -q -m "feat(order): validate limit price against +/-10% band"
echo "class PriceBandValidatorTest {}"       > src/PriceBandValidatorTest.java
git add . && git commit -q -m "test(order): cover price band edge cases"
git push -q -u origin feature/ORD-142-limit-price-band       # open a PR into develop

# Meanwhile someone else lands work on develop ...
git switch -q develop
echo "logging=json" > app.properties
git add . && git commit -q -m "chore(config): switch to JSON logs"
git push -q origin develop

# ... so the feature branch is updated before merge. Rebase is fine here because the
# branch is yours alone; then a NORMAL push would be rejected -> use --force-with-lease.
git switch -q feature/ORD-142-limit-price-band
git fetch -q origin
git rebase -q origin/develop
git push -q --force-with-lease origin feature/ORD-142-limit-price-band

# PR approved -> merge with --no-ff so develop keeps one merge commit per feature
git switch -q develop
git merge -q --no-ff feature/ORD-142-limit-price-band -m "Merge feature/ORD-142-limit-price-band into develop"
git push -q origin develop
git branch -q -d feature/ORD-142-limit-price-band             # git flow feature finish
git push -q origin --delete feature/ORD-142-limit-price-band

# --- 2. Release 1.1.0 ---------------------------------------------------------
git switch -q -c release/1.1.0 develop               # git flow release start 1.1.0
echo "1.1.0" > VERSION                               # bump version ONLY on the release branch
git commit -q -am "chore(release): bump version to 1.1.0"
git push -q -u origin release/1.1.0                  # QA / UAT environment deploys from here

# Stabilisation: only fixes go on the release branch, no new features
echo "class PriceBandValidator { /* null-safe */ }" > src/PriceBandValidator.java
git commit -q -am "fix(order): handle null limit price in band check"
git push -q origin release/1.1.0                     # in real life this fix arrives via a PR into release/1.1.0

# Finish: release -> main (tag) -> back into develop so the fix is not lost
git switch -q main
git merge -q --no-ff release/1.1.0 -m "Merge release/1.1.0 into main"
git tag -a v1.1.0 -m "order-service 1.1.0"
git switch -q develop
git merge -q --no-ff release/1.1.0 -m "Merge release/1.1.0 into develop"
git branch -q -d release/1.1.0                       # git flow release finish 1.1.0
git push -q origin main develop --follow-tags
git push -q origin --delete release/1.1.0

# --- 3. Hotfix 1.1.1: production bug, develop already has unreleased work ----
git switch -q develop
echo "class SmartRouter {}" > src/SmartRouter.java   # unreleased work that must NOT ship in the hotfix
git add . && git commit -q -m "feat(routing): smart order routing skeleton"

git switch -q -c hotfix/1.1.1 v1.1.0                 # git flow hotfix start 1.1.1 (from main / the tag)
echo "class PriceBandValidator { /* null-safe, scale-safe */ }" > src/PriceBandValidator.java
git commit -q -am "fix(order): compare prices with compareTo, not equals (scale bug)"
echo "1.1.1" > VERSION
git commit -q -am "chore(release): bump version to 1.1.1"
git push -q -u origin hotfix/1.1.1                   # PR(s) into main; pipeline runs the full test suite

git switch -q main
git merge -q --no-ff hotfix/1.1.1 -m "Merge hotfix/1.1.1 into main"
git tag -a v1.1.1 -m "order-service 1.1.1"
git switch -q develop
# If a release/* branch were open, merge the hotfix into THAT branch instead of develop.
# This merge CAN conflict, e.g. if develop already bumped VERSION/pom.xml for the next release.
# Resolve explicitly and keep whatever develop should say next; here we take the hotfix side.
if ! git merge -q --no-ff hotfix/1.1.1 -m "Merge hotfix/1.1.1 into develop" 2>/dev/null; then
  git diff --name-only --diff-filter=U               # list conflicted files
  git checkout --theirs VERSION                      # take the hotfix's version number
  git add VERSION
  git commit -q --no-edit
fi
git branch -q -d hotfix/1.1.1                        # git flow hotfix finish 1.1.1
git push -q origin main develop --follow-tags
git push -q origin --delete hotfix/1.1.1

# --- 4. Show the result -------------------------------------------------------
echo "== tags on main =="
git tag --merged main
echo "== develop contains the hotfix commits? =="
# v1.1.1 is the merge commit on main; its 2nd parent (^2) is the tip of the hotfix branch
git merge-base --is-ancestor "v1.1.1^2" develop && echo "yes"
echo "== VERSION on develop ==" && cat VERSION
echo "== main does NOT contain unreleased SmartRouter? =="
git ls-tree -r --name-only main | grep -q SmartRouter && echo "LEAKED" || echo "correct, not on main"
echo "== history =="
git log --graph --oneline --decorate --all
