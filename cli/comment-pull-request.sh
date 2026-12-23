#!/bin/bash
# Says on the pull request which translations it changes and which locales it leaves behind: one
# comment, edited at each push. Run by action.yml from the checkout of the pull request.
#
# usage: comment-pull-request.sh <project directory>
# env: GH_TOKEN, GITHUB_REPOSITORY, RUNNER_TEMP, PR, BASE_SHA, HEAD_SHA
#
# It never fails the job: a pull request from a fork has a read-only token, and the check that follows
# is what a job is made to fail on.
set -uo pipefail

project=${1:-.}
marker='<!-- i18n-support-plus:translations -->'
# GitHub refuses a longer comment.
max_length=60000

skip() {
  echo "::warning title=Translation comment::$1"
  exit 0
}

# actions/checkout leaves the merge of the pull request into its base: its first parent is the base.
# Any other checkout is compared with the commit the pull request started from.
parents=($(git cat-file -p HEAD | sed -n 's/^parent //p'))
if [ "${#parents[@]}" -eq 2 ]; then
  base=${parents[0]}
else
  base=$(gh api "repos/$GITHUB_REPOSITORY/compare/$BASE_SHA...$HEAD_SHA" --jq .merge_base_commit.sha) \
    || skip "the commit the pull request started from was not found"
fi
earlier="$RUNNER_TEMP/i18n-check-base"
git cat-file -e "$base^{commit}" 2> /dev/null || git fetch --quiet --depth=1 origin "$base" || skip "$base could not be fetched"
git worktree add --quiet --force --detach "$earlier" "$base" || skip "$base could not be checked out"
trap 'git worktree remove --force "$earlier"' EXIT

# A project the pull request creates: nothing to compare with, every key is new.
mkdir -p "$earlier/$project"
report=$(i18n-check "$project" --since "$earlier/$project")
# 1 only says that locales were left behind.
[ $? -le 1 ] || skip "i18n-check could not compare the translations"

existing=$(gh api --paginate "repos/$GITHUB_REPOSITORY/issues/$PR/comments" \
  --jq ".[] | select(.user.type == \"Bot\" and (.body | startswith(\"$marker\"))) | .id" | head -n 1)
# Nothing to say, unless an earlier push had.
if [[ "$report" != *'|'* && -z "$existing" ]]; then exit 0; fi

body="$marker
${report:0:$max_length}"
if [ -n "$existing" ]; then
  gh api --silent -X PATCH "repos/$GITHUB_REPOSITORY/issues/comments/$existing" -f body="$body"
else
  gh api --silent "repos/$GITHUB_REPOSITORY/issues/$PR/comments" -f body="$body"
fi || skip "the comment could not be written: the job needs the permission pull-requests: write, which a pull request from a fork never has"
