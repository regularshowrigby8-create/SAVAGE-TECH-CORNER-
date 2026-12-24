#!/usr/bin/env bash
# Copies the REAL app sources (verbatim) into this JVM harness so the
# live test exercises the exact PluginEngine/registry code that
# ships in the APK — no reimplementation, no drift. Copied files land
# in src/main/kotlin/dev/... which is gitignored (see .gitignore);
# the committed harness files are Main.kt + the Android stubs.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SRC="$ROOT/nova-tv/android/app/src/main/java/dev/nova/tv"
DST="$ROOT/tools/plugin-engine-live/src/main/kotlin/dev/nova/tv"

copy() {
    mkdir -p "$DST/$(dirname "$1")"
    cp "$SRC/$1" "$DST/$1"
    echo "copied $1"
}

copy "finder/plugin/PluginEngine.kt"
# §58 Stage B: the website fleet (WebsiteFinder/BuiltInWebsites/ServerRegistry/
# HosterExtractors/ProviderProtocols/Embed*) is deleted; the registry path,
# NativeServers, WebsiteRules and the moved SiteTypes are what remain.
for f in WebsiteRules NativeServers PackerUnpacker SiteTypes; do
    copy "finder/website/$f.kt"
done
# §58: the Streamflix extractor corpus (registry dispatch path).
copy "finder/streamflix/models/Video.kt"
for f in "$SRC/finder/streamflix/extractors"/*.kt; do
    copy "finder/streamflix/extractors/$(basename "$f")"
done
copy "finder/FinderRules.kt"
copy "finder/CatalogueIdentity.kt"
copy "finder/ServerDirectory.kt"
copy "player/engine/SourceFailoverPolicy.kt"
copy "player/engine/ServerPlaybackEngine.kt"
copy "finder/DualAudio.kt"
copy "data/model/Models.kt"
copy "data/remote/HttpClient.kt"
copy "data/remote/NovaDns.kt"
copy "data/repo/LibraryStore.kt"
copy "data/repo/DiagTrace.kt"
copy "finder/AssistantMemory.kt"
echo "prepare: real app sources copied into harness"
