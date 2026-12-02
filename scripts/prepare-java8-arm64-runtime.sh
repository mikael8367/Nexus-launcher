#!/usr/bin/env bash
set -euo pipefail

# Pinned MojoLauncher OpenJDK 8 Mobile release asset. The rolling tag is mutable;
# the SHA-256 pin prevents silently accepting a replacement asset.
readonly SOURCE_URL="https://github.com/MojoLauncher/android-openjdk-build-multiarch/releases/download/rolling/jre8-pojav.zip"
readonly SOURCE_SHA256="a97cf40dc2eb1e642c3b5188260d7c42908a8f603556cc52492bf29d03eab6b3"
readonly SOURCE_ASSET_ID="666933890"
readonly SOURCE_REPOSITORY="MojoLauncher/android-openjdk-build-multiarch"

OUT_DIR="${1:?Informe a pasta de saída}"
mkdir -p "$OUT_DIR"
OUT_DIR="$(cd "$OUT_DIR" && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

command -v curl >/dev/null
command -v unzip >/dev/null
command -v python3 >/dev/null
command -v readelf >/dev/null
command -v zip >/dev/null
command -v xz >/dev/null

curl --fail --location --retry 3 --retry-all-errors \
  --connect-timeout 20 --max-time 900 \
  "$SOURCE_URL" -o "$WORK/jre8-pojav.zip"

printf '%s  %s\n' "$SOURCE_SHA256" "$WORK/jre8-pojav.zip" | sha256sum --check --status

# The upstream ZIP is a flat container. Select only the universal and ARM64
# payloads; do not copy ARM32, x86 or x86_64 runtime payloads into Nexus.
unzip -Z1 "$WORK/jre8-pojav.zip" > "$WORK/zip-list.txt"
for required in universal.tar.xz bin-arm64.tar.xz; do
  if ! grep -Fxq "$required" "$WORK/zip-list.txt"; then
    echo "Pacote upstream não contém $required" >&2
    exit 1
  fi
done
if grep -Eq '(^/|(^|/)\.\.(\/|$)|\\)' "$WORK/zip-list.txt"; then
  echo "O ZIP upstream contém caminho inseguro." >&2
  exit 1
fi
unzip -p "$WORK/jre8-pojav.zip" universal.tar.xz > "$WORK/universal.tar.xz"
unzip -p "$WORK/jre8-pojav.zip" bin-arm64.tar.xz > "$WORK/bin-arm64.tar.xz"
test -s "$WORK/universal.tar.xz"
test -s "$WORK/bin-arm64.tar.xz"

# Validate each USTAR member before extraction. Only regular files and
# directories are accepted; links, devices, traversal, duplicate paths and
# archive extensions are rejected.
python3 - "$WORK/universal.tar.xz" "$WORK/bin-arm64.tar.xz" "$WORK/runtime" <<'PY'
import os
import pathlib
import shutil
import sys
import tarfile

archives = sys.argv[1:3]
root = pathlib.Path(sys.argv[3]).resolve()
root.mkdir(parents=True, exist_ok=False)
total_bytes = 0
total_entries = 0
MAX_FILE = 256 * 1024 * 1024
MAX_TOTAL = 512 * 1024 * 1024
MAX_ENTRIES = 30000
merged = {}

for archive in archives:
    local = set()
    with tarfile.open(archive, mode="r:xz") as tf:
        for member in tf:
            total_entries += 1
            if total_entries > MAX_ENTRIES:
                raise SystemExit("TAR contém entradas demais.")
            if member.pax_headers or getattr(member, "sparse", None):
                raise SystemExit("Extensões TAR não são permitidas.")
            raw = member.name
            while raw.startswith("./"):
                raw = raw[2:]
            if raw in ("", "."):
                if not member.isdir():
                    raise SystemExit("Entrada TAR aponta para a raiz.")
                continue
            p = pathlib.PurePosixPath(raw)
            if p.is_absolute() or any(part in ("", ".", "..") for part in p.parts):
                raise SystemExit("Caminho TAR inseguro.")
            if any(ord(ch) < 0x20 or ord(ch) > 0x7e for ch in raw):
                raise SystemExit("Nome TAR fora do conjunto ASCII permitido.")
            name = p.as_posix()
            if name in local:
                raise SystemExit("Caminho duplicado dentro do TAR.")
            local.add(name)
            if not (member.isdir() or member.isreg()):
                raise SystemExit("Links e arquivos especiais TAR não são aceitos.")
            if member.size < 0 or member.size > MAX_FILE:
                raise SystemExit("Arquivo TAR excede o limite permitido.")
            if member.isdir() and member.size != 0:
                raise SystemExit("Diretório TAR contém dados.")
            total_bytes += member.size
            if total_bytes > MAX_TOTAL:
                raise SystemExit("Runtime expandido excede 512 MiB.")

            target = root.joinpath(*p.parts)
            resolved = target.resolve()
            if resolved != root and root not in resolved.parents:
                raise SystemExit("Caminho TAR sai da pasta de staging.")
            prior = merged.get(name)
            if prior is not None:
                if prior != "dir" or not member.isdir():
                    raise SystemExit("Conflito entre os pacotes universal e ARM64.")
            else:
                merged[name] = "dir" if member.isdir() else "file"

            if member.isdir():
                target.mkdir(parents=True, exist_ok=True)
                if not target.is_dir():
                    raise SystemExit("Conflito de diretório durante extração.")
            else:
                target.parent.mkdir(parents=True, exist_ok=True)
                if target.exists():
                    raise SystemExit("Arquivo duplicado durante extração.")
                source = tf.extractfile(member)
                if source is None:
                    raise SystemExit("Não foi possível ler entrada TAR.")
                with source, target.open("xb") as output:
                    shutil.copyfileobj(source, output, length=1024 * 1024)
                os.chmod(target, member.mode & 0o777)
PY

RUNTIME="$WORK/runtime"
test -f "$RUNTIME/release"
grep -Eq '^JAVA_VERSION="1\.8\.0([_+.-][^"]*)?"$' "$RUNTIME/release"
grep -Fxq 'OS_ARCH="aarch64"' "$RUNTIME/release"
test -f "$RUNTIME/bin/java"
test -x "$RUNTIME/bin/java"
test -f "$RUNTIME/lib/rt.jar" || test -f "$RUNTIME/lib/rt.jar.pack"

find "$RUNTIME" -type l -print -quit | grep -q . && {
  echo "Runtime contém link simbólico; pacote recusado." >&2
  exit 1
}

find_one() {
  local found=""
  for candidate in "$@"; do
    if [ -f "$RUNTIME/$candidate" ]; then
      if [ -n "$found" ]; then
        echo "Biblioteca duplicada/ambígua: $found e $candidate" >&2
        exit 1
      fi
      found="$candidate"
    fi
  done
  [ -n "$found" ] || { echo "Biblioteca obrigatória ausente: $*" >&2; exit 1; }
  printf '%s' "$found"
}

JVM="$(find_one lib/server/libjvm.so lib/aarch64/server/libjvm.so lib/client/libjvm.so \
  lib/aarch64/client/libjvm.so lib/arm64-v8a/server/libjvm.so lib/arm64-v8a/client/libjvm.so \
  jre/lib/aarch64/server/libjvm.so jre/lib/aarch64/client/libjvm.so)"
JLI="$(find_one lib/libjli.so lib/aarch64/libjli.so lib/aarch64/jli/libjli.so \
  lib/arm64-v8a/libjli.so lib/arm64-v8a/jli/libjli.so lib/jli/libjli.so \
  jre/lib/aarch64/jli/libjli.so)"
for elf in "$RUNTIME/bin/java" "$RUNTIME/$JVM" "$RUNTIME/$JLI"; do
  readelf -h "$elf" | grep -q 'Class:.*ELF64'
  readelf -h "$elf" | grep -q 'Machine:.*AArch64'
done

# Create a standalone ARM64-only runtime archive for APK assets.
rm -f "$OUT_DIR/java8-arm64-runtime.zip" "$OUT_DIR/java8-arm64-runtime.zip.sha256"
(
  cd "$RUNTIME"
  zip -q -r -X "$OUT_DIR/java8-arm64-runtime.zip" .
)
(
  cd "$OUT_DIR"
  sha256sum java8-arm64-runtime.zip > java8-arm64-runtime.zip.sha256
  cat > java8-arm64-runtime.json <<EOF
{
  "javaMajor": 8,
  "architecture": "aarch64",
  "platform": "Android",
  "sourceRepository": "$SOURCE_REPOSITORY",
  "sourceAssetId": "$SOURCE_ASSET_ID",
  "sourceUrl": "$SOURCE_URL",
  "sourceSha256": "$SOURCE_SHA256",
  "runtimeArchive": "java8-arm64-runtime.zip"
}
EOF
)
echo "Java 8 ARM64 Android preparado e validado estruturalmente."
