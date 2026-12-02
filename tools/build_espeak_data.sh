#!/usr/bin/env bash
# Rebuilds the 13 bundled English espeak-ng files from editable eSpeak NG source, so the APK's
# phonetic data is a build product instead of a download. The output is byte-identical to the
# upstream espeak-ng-data archive the fetch script pins (the hashes below are the same).
#
# Usage:
#   tools/build_espeak_data.sh                                        # uses the vendor/espeak-ng submodule
#   tools/build_espeak_data.sh --download                             # verified ZIP instead of the submodule
#   tools/build_espeak_data.sh --source /path/to/espeak-ng-checkout
set -euo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
MAIN="$HERE/app/src/main"
ZIP_SHA=e4e262cbe34f7fe21f91f1ba3397f2728e1f30eafbae7853f2b753a9ed13f0dd
SRC_REV=ed530aa113046142eb5115cf2fc9157854d0ffe1

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

case "${1:-}" in
  --source) SRC="${2:?missing source directory}"; [ -d "$SRC" ] || { echo "no such source dir: $SRC" >&2; exit 1; } ;;
  --download)
    curl -sSfL -o "$TMP/e.zip" "https://github.com/csukuangfj/espeak-ng/archive/$SRC_REV.zip"
    got=$(sha256sum "$TMP/e.zip" | cut -d' ' -f1)
    [ "$got" = "$ZIP_SHA" ] || { echo "SHA-256 MISMATCH source zip: $got" >&2; exit 1; }
    unzip -q "$TMP/e.zip" -d "$TMP"
    SRC="$TMP/espeak-ng-$SRC_REV"
    ;;
  "")
    SRC="$HERE/vendor/espeak-ng"
    [ -d "$SRC" ] || { echo "submodule not checked out: run git submodule update --init" >&2; exit 2; }
    ;;
  *) echo "usage: $0 [--source <dir> | --download]" >&2; exit 2 ;;
esac

# Same configuration the docs pin: static, CLI + data only, no audio backends.
cmake -S "$SRC" -B "$TMP/build" -G 'Unix Makefiles' -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_INSTALL_PREFIX="$TMP/install" -DBUILD_SHARED_LIBS=OFF -DBUILD_ESPEAK_NG_EXE=ON \
  -DBUILD_ESPEAK_NG_TESTS=OFF -DUSE_ASYNC=OFF -DUSE_MBROLA=OFF -DUSE_LIBSONIC=OFF \
  -DUSE_LIBPCAUDIO=OFF -DUSE_KLATT=OFF -DUSE_SPEECHPLAYER=OFF > "$TMP/cmake.log" 2>&1
cmake --build "$TMP/build" --target espeak-ng-bin -- -j2 > "$TMP/build.log" 2>&1
cmake --build "$TMP/build" --target data -- -j2 >> "$TMP/build.log" 2>&1
cmake --install "$TMP/build" > "$TMP/install.log" 2>&1

FILES=$(cat <<'LIST'
phontab 886f3fa402cb0ba73d483aa8ad000af47a6b7cc06293c75a97913fba68a530f6
phonindex 3ca7b8fa3b42624e4b0f152707e7a39245fce569aa99ea47c055d9e622fcf0c4
phondata 4e0288957874029a8c3c9f41a8f517ad4bf18127046decbdd4b9d1d6807ce3a3
intonations 3f8af65fd3eda9759a10f021d61361c120871f463515229c925995c7f90918cc
en_dict 71bd330ba8a2e3e8076e631508208ef49449d6147c17b7bd2b4b1e1468292e35
lang/gmw/en 4605d5330801de3641c6e366d15f129ea1f5ffbce8722642aba01ace07ab9c83
lang/gmw/en-US 41534c2a22df5dd4f1052ff9e1a33a3ea7bff5a26b5c02bdad5ba8ddb7524704
lang/gmw/en-US-nyc e8ee9168376d1f7d9e7dcda7c4644c36c529a8bea816e6380895364db46ea2e3
lang/gmw/en-029 faeb8cb201056775f733acbd908c66555fe57bf01cb063920f178f389cbf85d3
lang/gmw/en-GB-scotland 1ce4282c1f4385dbaf0035e799b2ab1ee9e9a3ab4829100594a3047727b52353
lang/gmw/en-GB-x-gbclan 2040e176f1f7f27bdce81c32d7e2b1662449d54d264afd3c0ed871b8e42b6e46
lang/gmw/en-GB-x-gbcwmd 927a5ab891c65b30b4426b151d1623a01024f6b773a38497ba1c90cd77a95747
lang/gmw/en-GB-x-rp d0625af7f58561b1b8cf96fd7f93eee6553bcb3eadb9020ae0757bf96e5115e5
LIST
)

rm -rf "$MAIN/assets/espeak-ng-data"
while read -r f sha; do
  src="$TMP/install/share/espeak-ng-data/$f"
  got=$(sha256sum "$src" | cut -d' ' -f1)
  [ "$got" = "$sha" ] || { echo "SHA-256 MISMATCH $f: got $got" >&2; exit 1; }
  mkdir -p "$(dirname "$MAIN/assets/espeak-ng-data/$f")"
  cp -f "$src" "$MAIN/assets/espeak-ng-data/$f"
  echo "ok  $f"
done <<<"$FILES"

echo "Rebuilt the bundled English espeak-ng data from source."
