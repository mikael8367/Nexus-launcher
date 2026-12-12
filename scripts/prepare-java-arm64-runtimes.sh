#!/usr/bin/env bash
set -euo pipefail

# Immutable SHA-256 pins from the MojoLauncher rolling release API.
# The release tag is mutable; each downloaded asset is checked against its
# published digest before any extraction.
readonly SOURCE_REPOSITORY="MojoLauncher/android-openjdk-build-multiarch"
readonly BASE_URL="https://github.com/MojoLauncher/android-openjdk-build-multiarch/releases/download/rolling"

OUT_DIR="${1:?Informe a pasta de saída}"
shift
if [ "$#" -eq 0 ]; then set -- 8 17 21 25; fi
mkdir -p "$OUT_DIR"
OUT_DIR="$(cd "$OUT_DIR" && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

for tool in curl unzip python3 readelf zip xz sha256sum; do
  command -v "$tool" >/dev/null || { echo "Ferramenta obrigatória ausente: $tool" >&2; exit 1; }
done

prepare_one() {
  local major="$1" digest="$2" asset_id="$3"
  local archive="jre${major}-pojav.zip"
  local url="$BASE_URL/$archive"
  local source="$WORK/$archive"
  local root="$WORK/runtime-$major"
  local output="$OUT_DIR/java$major-arm64-android.zip"

  echo "Baixando OpenJDK $major Android ARM64..."
  curl --fail --location --retry 3 --retry-all-errors \
    --connect-timeout 20 --max-time 900 "$url" -o "$source"
  printf '%s  %s\n' "$digest" "$source" | sha256sum --check --status

  unzip -Z1 "$source" > "$WORK/zip-list-$major.txt"
  duplicate="$(sort "$WORK/zip-list-$major.txt" | uniq -d)"
  if [ -n "$duplicate" ]; then
    echo "ZIP Java $major contém entradas duplicadas:" >&2
    printf '%s\n' "$duplicate" >&2
    exit 1
  fi
  while IFS= read -r member; do
    case "$member" in
      universal.tar.xz|bin-arm64.tar.xz|bin-arm.tar.xz|bin-x86.tar.xz|bin-x86_64.tar.xz|version)
        ;;
      *)
        echo "ZIP Java $major contém membro não permitido: $member" >&2
        exit 1
        ;;
    esac
  done < "$WORK/zip-list-$major.txt"
  for required in universal.tar.xz bin-arm64.tar.xz; do
    grep -Fxq "$required" "$WORK/zip-list-$major.txt" || {
      echo "Pacote Java $major não contém $required" >&2; exit 1;
    }
  done
  if grep -Eq '(^/|(^|/)\.\.(\/|$)|\\)' "$WORK/zip-list-$major.txt"; then
    echo "ZIP Java $major contém caminho inseguro." >&2; exit 1
  fi

  unzip -p "$source" universal.tar.xz > "$WORK/universal-$major.tar.xz"
  unzip -p "$source" bin-arm64.tar.xz > "$WORK/bin-arm64-$major.tar.xz"
  test -s "$WORK/universal-$major.tar.xz"
  test -s "$WORK/bin-arm64-$major.tar.xz"

  python3 - "$WORK/universal-$major.tar.xz" "$WORK/bin-arm64-$major.tar.xz" "$root" <<'PY'
import os
import pathlib
import shutil
import sys
import tarfile

root = pathlib.Path(sys.argv[3]).resolve()
root.mkdir(parents=True, exist_ok=False)
total_bytes = 0
total_entries = 0
MAX_FILE = 256 * 1024 * 1024
MAX_TOTAL = 768 * 1024 * 1024
MAX_ENTRIES = 40000
merged = {}
deferred_links = []

def safe_link_target(name, linkname, is_symlink):
    if not linkname or linkname.startswith("/") or "\\" in linkname or ":" in linkname:
        raise SystemExit("Link TAR com destino absoluto ou inválido.")
    if any(ord(ch) < 0x20 or ord(ch) > 0x7e for ch in linkname):
        raise SystemExit("Destino de link TAR fora do conjunto ASCII.")
    parts = [] if not is_symlink else list(pathlib.PurePosixPath(name).parent.parts)
    for part in linkname.split("/"):
        if part in ("", "."):
            continue
        if part == "..":
            if not parts:
                raise SystemExit("Link TAR escapa da raiz do runtime.")
            parts.pop()
        else:
            parts.append(part)
    if not parts:
        raise SystemExit("Link TAR aponta para a raiz do runtime.")
    return pathlib.PurePosixPath(*parts).as_posix()

for archive in sys.argv[1:3]:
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
            if member.isdir() and raw.endswith("/"):
                raw = raw[:-1]
            raw_parts = raw.split("/")
            if raw.startswith("/") or any(part in ("", ".", "..") for part in raw_parts):
                raise SystemExit("Caminho TAR inseguro.")
            if any(ord(ch) < 0x20 or ord(ch) > 0x7e for ch in raw):
                raise SystemExit("Nome TAR fora do conjunto ASCII permitido.")
            name = pathlib.PurePosixPath(raw).as_posix()
            if name in local:
                raise SystemExit("Caminho duplicado dentro do TAR.")
            local.add(name)

            is_link = member.issym() or member.islnk()
            if not (member.isdir() or member.isreg() or is_link):
                raise SystemExit("Tipo de entrada TAR não permitido.")
            if member.size < 0 or member.size > MAX_FILE:
                raise SystemExit("Arquivo TAR excede o limite permitido.")
            if (member.isdir() or is_link) and member.size != 0:
                raise SystemExit("Diretório/link TAR contém dados.")
            if member.isdir():
                kind = "dir"
            elif is_link:
                kind = "link"
            else:
                kind = "file"

            total_bytes += member.size
            if total_bytes > MAX_TOTAL:
                raise SystemExit("Runtime expandido excede 768 MiB.")

            target = root.joinpath(*pathlib.PurePosixPath(name).parts)
            resolved = target.resolve()
            if resolved != root and root not in resolved.parents:
                raise SystemExit("Caminho TAR sai da pasta de staging.")
            prior = merged.get(name)
            if prior is not None:
                if prior != "dir" or kind != "dir":
                    raise SystemExit("Conflito entre os pacotes universal e ARM64.")
            else:
                merged[name] = kind

            if member.isdir():
                target.mkdir(parents=True, exist_ok=True)
                if not target.is_dir():
                    raise SystemExit("Conflito de diretório durante extração.")
            elif is_link:
                resolved_link = safe_link_target(name, member.linkname, member.issym())
                deferred_links.append((name, resolved_link, member.mode & 0o777, member.issym()))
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

# Materialize only safe, relative links whose final targets are files already present
# in this runtime. No symlink is left in the installed package.
pending = list(deferred_links)
while pending:
    remaining = []
    progress = False
    for name, target_name, mode, is_symlink in pending:
        output = root.joinpath(*pathlib.PurePosixPath(name).parts)
        target = root.joinpath(*pathlib.PurePosixPath(target_name).parts)
        if target.is_file() and not target.is_symlink():
            output.parent.mkdir(parents=True, exist_ok=True)
            if output.exists():
                raise SystemExit("Conflito ao materializar link TAR.")
            shutil.copyfile(target, output)
            os.chmod(output, mode)
            progress = True
        else:
            remaining.append((name, target_name, mode, is_symlink))
    if not progress:
        names = ", ".join(item[0] for item in remaining[:5])
        raise SystemExit("Links TAR não resolvidos ou apontando para diretórios: " + names)
    pending = remaining
PY
  python3 - "$root" "$major" <<'PY'
import os, pathlib, re, sys
root = pathlib.Path(sys.argv[1])
expected = int(sys.argv[2])
release = root / "release"
if not release.is_file() or release.stat().st_size > 65536:
    raise SystemExit("Runtime sem release válido.")
text = release.read_text(encoding="utf-8")
m = re.search(r'^JAVA_VERSION="([^"]+)"$', text, re.M)
arch = re.search(r'^OS_ARCH="([^"]+)"$', text, re.M)
if not m or not arch:
    raise SystemExit("Metadados JAVA_VERSION/OS_ARCH ausentes.")
version = m.group(1)
major = 8 if version.startswith("1.8.") or version == "1.8" else int(version.split(".")[0])
if major != expected or arch.group(1) not in ("aarch64", "arm64"):
    raise SystemExit("Versão/arquitetura do runtime não corresponde ao pacote solicitado.")
if expected == 8 and not ((root / "lib/rt.jar").is_file() or (root / "lib/rt.jar.pack").is_file()):
    raise SystemExit("Java 8 sem rt.jar.")
if not (root / "bin/java").is_file() or not os.access(root / "bin/java", os.X_OK):
    raise SystemExit("bin/java ausente ou não executável.")
if any(p.is_symlink() for p in root.rglob("*")):
    raise SystemExit("Runtime contém link simbólico.")
PY

  local jvm=""
  for candidate in \
      lib/server/libjvm.so lib/aarch64/server/libjvm.so \
      lib/client/libjvm.so lib/aarch64/client/libjvm.so \
      lib/arm64-v8a/server/libjvm.so lib/arm64-v8a/client/libjvm.so \
      jre/lib/aarch64/server/libjvm.so jre/lib/aarch64/client/libjvm.so; do
    if [ -f "$root/$candidate" ]; then
      if [ -n "$jvm" ]; then echo "libjvm.so ambígua no Java $major." >&2; exit 1; fi
      jvm="$candidate"
    fi
  done
  [ -n "$jvm" ] || { echo "Java $major sem libjvm.so." >&2; exit 1; }

  local jli=""
  for candidate in \
      lib/libjli.so lib/aarch64/libjli.so lib/aarch64/jli/libjli.so \
      lib/arm64-v8a/libjli.so lib/arm64-v8a/jli/libjli.so \
      lib/jli/libjli.so jre/lib/aarch64/jli/libjli.so; do
    if [ -f "$root/$candidate" ]; then
      if [ -n "$jli" ]; then echo "libjli.so ambígua no Java $major." >&2; exit 1; fi
      jli="$candidate"
    fi
  done
  [ -n "$jli" ] || { echo "Java $major sem libjli.so." >&2; exit 1; }

  for elf in "$root/bin/java" "$root/$jvm" "$root/$jli"; do
    readelf -h "$elf" | grep -q 'Class:.*ELF64'
    readelf -h "$elf" | grep -q 'Machine:.*AArch64'
  done

  rm -f "$output"
  (cd "$root" && zip -q -r -X "$output" .)
  (
    cd "$OUT_DIR"
    sha256sum "java$major-arm64-android.zip" > "java$major-arm64-android.zip.sha256"
    cat > "java$major-arm64-android.json" <<EOF
{
  "javaMajor": $major,
  "architecture": "aarch64",
  "platform": "Android",
  "sourceRepository": "$SOURCE_REPOSITORY",
  "sourceAssetId": "$asset_id",
  "sourceUrl": "$url",
  "sourceSha256": "$digest",
  "runtimeArchive": "java$major-arm64-android.zip"
}
EOF
  )
  unzip -t "$output" >/dev/null
  echo "Java $major ARM64 validado estruturalmente."
}

for major in "$@"; do
  case "$major" in
    8)
      prepare_one 8 "a97cf40dc2eb1e642c3b5188260d7c42908a8f603556cc52492bf29d03eab6b3" 666933890
      ;;
    17)
      prepare_one 17 "c0f1cf02a567b07ea1e3bba2114eec1657b6e51513c9af7958cae27e4f614440" 334025496
      ;;
    21)
      prepare_one 21 "66f909c75319ba538b3181da15b6bf2ec3419f9628b9e9e0670a1bf2de5d7550" 305455633
      ;;
    25)
      prepare_one 25 "2fcdc78670a728d10328da77660e9fc092f766e1e92d83ec242c27f0735f5c7e" 334025479
      ;;
    *)
      echo "Versão Java não suportada: $major" >&2
      exit 2
      ;;
  esac
done

echo "Os runtimes Java ARM64 solicitados foram empacotados."
