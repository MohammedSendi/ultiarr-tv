#!/usr/bin/env bash
# Keeps the TV app up to date: every INTERVAL_HOURS it fetches our branch and the official releases, merges a new
# release when there is one, builds and signs the app, and puts it where the ultiarr server serves it from.
#
#   /builder/repo.git   our fork (branch "ultiarr"); pushed to from the development machine
#   /builder/keys       signing.properties and the keystore it names
#   /out                the ultiarr server's tv folder (ultiarr-tv.apk, version.json, status.json)
set -uo pipefail
BUILDER=/builder
OUT=/out
INTERVAL_HOURS="${INTERVAL_HOURS:-6}"
CMDLINE_TOOLS="https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip"
mkdir -p "$HOME" "$OUT" "$GRADLE_USER_HOME"
git config --global user.name "ultiarr-tv builder"
git config --global user.email "builder@ultiarr.invalid"
git config --global --add safe.directory '*'

status() { # state, message
	local message="${2//\\/ }"; message="${message//\"/\'}"; message="${message//$'\n'/ }"
	printf '{"state":"%s","message":"%s","checked":"%s"}\n' "$1" "$message" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" > "$OUT/status.json.tmp"
	mv "$OUT/status.json.tmp" "$OUT/status.json"
}

once() {
	if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
		echo "Installing the Android build tools (first run only)"
		mkdir -p "$ANDROID_HOME/cmdline-tools" && cd "$ANDROID_HOME/cmdline-tools" || return 1
		curl -fsSL -o tools.zip "$CMDLINE_TOOLS" && unzip -q -o tools.zip && rm -rf latest && mv cmdline-tools latest && rm tools.zip || return 1
		yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null 2>&1
	fi

	if [ ! -d "$BUILDER/work/.git" ]; then
		[ -d "$BUILDER/repo.git" ] || { status waiting "The app's source has not been put on the server yet."; return 0; }
		git clone --quiet --branch ultiarr "$BUILDER/repo.git" "$BUILDER/work" || return 1
	fi
	cd "$BUILDER/work" || return 1
	git fetch --quiet origin || return 1
	if ! git merge --quiet --ff-only origin/ultiarr 2>/dev/null; then
		# Our branch was rewritten or the two sides differ: what was pushed wins.
		git reset --quiet --hard origin/ultiarr || return 1
	fi

	local log="$BUILDER/last-build.log"
	ULTIARR_TV_SIGNING="$BUILDER/keys/signing.properties" ULTIARR_TV_BUILT="$BUILDER/built-commit" \
		bash ultiarr/build.sh --merge-upstream > "$log" 2>&1
	local code=$?
	tail -3 "$log"
	if [ $code -eq 2 ]; then
		status conflict "$(grep -m1 'touch the same lines' "$log" || echo 'A new official release could not be merged automatically.')"
		return 0
	elif [ $code -ne 0 ]; then
		status failed "The build failed: $(grep -v '^$' "$log" | tail -1 | cut -c1-200)"
		return 0
	fi

	if [ -f ultiarr/dist/ultiarr-tv.apk ] && ! cmp -s ultiarr/dist/version.json "$OUT/version.json"; then
		cp ultiarr/dist/ultiarr-tv.apk "$OUT/ultiarr-tv.apk.tmp" && mv "$OUT/ultiarr-tv.apk.tmp" "$OUT/ultiarr-tv.apk"
		cp ultiarr/dist/version.json "$OUT/version.json"
	fi
	# A merge of an official release is kept, so the next build and the development machine both start from it.
	git push --quiet origin HEAD:ultiarr 2>/dev/null || true
	status ok "$(tail -1 "$log")"
}

while true; do
	once || status failed "The builder could not get its tools or the source. See its log."
	sleep "$((INTERVAL_HOURS * 3600))" &
	wait $!
done
