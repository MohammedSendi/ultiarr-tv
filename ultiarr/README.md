# Ultiarr TV

The official Jellyfin Android TV app with an ultiarr Discover section, updates from the ultiarr server, and a
handful of interface improvements. Our own code lives in `app/src/main/java/org/jellyfin/androidtv/ultiarr/`;
changes to official files are marked with `ultiarr:` comments so merges stay easy to read.

## Building

    JAVA_HOME=<jdk 21> ANDROID_HOME=<android sdk> ultiarr/build.sh [--merge-upstream]

The signed app lands in `ultiarr/dist/ultiarr-tv.apk` with a `version.json` beside it. Signing details come from
`~/Android/keys/signing.properties` (or the file named by `ULTIARR_TV_SIGNING`). The key must never change:
a TV refuses an update signed with a different one.

Versions are `<official version>-ultiarr.<n>`, where `n` counts our commits since that official release.

## Updates

`ultiarr/builder` is a small container that runs on the home server. Every six hours it fetches this branch and
the official releases, merges a new release if there is one, builds, and copies the app into the ultiarr
server's `tv` folder. ultiarr serves it at `/api/tv/version` and `/tv/ultiarr-tv.apk`, and the app offers the
update when it starts. If a merge does not apply cleanly the builder stops and says so in `/api/tv/version`
(`builder.state` is `conflict`); the previous app keeps working.
