#!/usr/bin/env bash
# Builds the signed Ultiarr TV app. With --merge-upstream it first brings in the newest official release.
#
#   ultiarr/build.sh                    build what is checked out
#   ultiarr/build.sh --merge-upstream   merge the newest official release tag, then build
#   ULTIARR_TV_BUILT=<file>             skip the build when the commit named in <file> is what is checked out
#                                       (after any merge), and write the commit there after a build
#
# Needs JAVA_HOME (Java 21), ANDROID_HOME, and a signing file (default ~/Android/keys/signing.properties)
# with keystore.file, keystore.password, signing.key.alias and signing.key.password.
# The result is written to ultiarr/dist/ultiarr-tv.apk with a version.json next to it.
set -euo pipefail
cd "$(dirname "$0")/.."

SIGNING="${ULTIARR_TV_SIGNING:-$HOME/Android/keys/signing.properties}"
[ -f "$SIGNING" ] || { echo "No signing file at $SIGNING" >&2; exit 1; }
prop() { grep "^$1=" "$SIGNING" | head -1 | cut -d= -f2-; }

if [ "${1:-}" = "--merge-upstream" ]; then
	git remote get-url upstream >/dev/null 2>&1 || git remote add upstream https://github.com/jellyfin/jellyfin-androidtv.git
	git fetch --quiet --tags upstream
	latest="$(git tag -l 'v*' --sort=-v:refname | grep -v -- '-' | head -1)"
	if git merge-base --is-ancestor "$latest" HEAD; then
		echo "Already includes the newest official release ($latest)."
	else
		echo "Merging official release $latest"
		if ! git merge --no-edit "$latest"; then
			# Files under .github that this fork has removed stay removed, also when the official ones changed.
			git status --porcelain | sed -n 's/^DU \(\.github\/.*\)$/\1/p' | while read -r file; do git rm --quiet -- "$file"; done
			if [ -n "$(git diff --name-only --diff-filter=U)" ] || ! git commit --no-edit; then
				git merge --abort
				echo "The official changes in $latest touch the same lines as ours. Merge it by hand." >&2
				exit 2
			fi
		fi
	fi
fi

if [ -n "${ULTIARR_TV_BUILT:-}" ] && [ -f "$ULTIARR_TV_BUILT" ] && [ "$(cat "$ULTIARR_TV_BUILT")" = "$(git rev-parse HEAD)" ]; then
	echo "Nothing new to build."
	exit 0
fi

base="$(git describe --tags --abbrev=0 --match 'v*')"
# Our build number counts the commits made since that official release came in, so it starts again at each
# merge and stays below 99 (the version code has two digits for it).
since="$(git rev-list --first-parent --ancestry-path "$base..HEAD" | tail -1)"
count=0
[ -n "$since" ] && count="$(git rev-list --count --first-parent "$since^..HEAD")"
[ -n "$(git status --porcelain)" ] && count=$((count + 1))
[ "$count" -ge 1 ] || count=1
[ "$count" -le 98 ] || { echo "Too many builds on top of $base for the version number; merge a newer official release." >&2; exit 1; }
version="${base#v}-ultiarr.$count"
# The same number the app is built with (see getVersionCode in buildSrc): MAJOR MINOR PATCH and our build count.
IFS=. read -r major minor patch <<< "${base#v}"
code=$((major * 1000000 + minor * 10000 + patch * 100 + count))

JELLYFIN_VERSION="$version" ./gradlew --no-daemon -q :app:assembleRelease \
	-Pkeystore.file="$(prop keystore.file)" -Pkeystore.password="$(prop keystore.password)" \
	-Psigning.key.alias="$(prop signing.key.alias)" -Psigning.key.password="$(prop signing.key.password)"

mkdir -p ultiarr/dist
cp "app/build/outputs/apk/release/ultiarr-tv-v$version-release.apk" ultiarr/dist/ultiarr-tv.apk
printf '{"version":"%s","code":%s,"official":"%s","built":"%s"}\n' "$version" "$code" "${base#v}" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" > ultiarr/dist/version.json
echo "Built ultiarr/dist/ultiarr-tv.apk ($version)"
[ -z "${ULTIARR_TV_BUILT:-}" ] || git rev-parse HEAD > "$ULTIARR_TV_BUILT"
