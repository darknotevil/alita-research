#!/bin/bash
# Install the pinned Android 9 host dependencies in a dedicated directory.
set -euo pipefail

if [[ $# != 1 || $1 != /* || $(uname -m) != x86_64 ]]; then
    echo "Usage on x86_64 Linux: bash host-tools.sh /absolute/path/to/host-tools" >&2
    exit 2
fi
target=$(realpath -m "$1")
[[ "$target" != / ]]
mkdir -p "$target/debs"
cd "$target/debs"

# All package hashes come from the original 6589 recovery build.
while read -r digest url; do
    file=${url##*/}
    if ! echo "$digest  $file" | sha256sum --check --status 2>/dev/null; then
        partial=$(mktemp "./$file.XXXXXX")
        trap 'rm -f -- "$partial"' EXIT
        curl --fail --location --retry 3 "$url" --output "$partial"
        echo "$digest  $partial" | sha256sum --check
        mv -- "$partial" "$file"
        trap - EXIT
    fi
    dpkg-deb --extract "$file" "$target"
done <<'PACKAGES'
02f4f7f52c4ce2fc4021793a931bfd85f7870554b8e4d56576d73a4ed0bdb390 https://deb.debian.org/debian/pool/main/n/ncurses/libncurses5_6.4-4_amd64.deb
85833c92314011b89bbead6f9a5a7a360b5ee4f9b95e001225afead4ebf9f7d3 https://deb.debian.org/debian/pool/main/p/python2.7/libpython2.7-minimal_2.7.18-8+deb11u1_amd64.deb
3e627d6d8992b853e000b8a4c09dda613fb767cdb711a2eac20ebc9f867b593c https://deb.debian.org/debian/pool/main/p/python2.7/libpython2.7-stdlib_2.7.18-8+deb11u1_amd64.deb
dd347f794e651039e7b4c391f86c674fed7f415b3dca6b0937beb0d470f09c1a https://deb.debian.org/debian/pool/main/n/ncurses/libtinfo5_6.4-4_amd64.deb
9d75084d1293f68f3c1a2ee677dea5baa4e010bac2d4c455d8e23177e97aa353 https://archive.ubuntu.com/ubuntu/pool/main/b/bison/bison_3.8.2+dfsg-1ubuntu0.24.04.1_amd64.deb
c5604f55827b50e3f568b4731b7799f86b147454c867be02bc141d9d8ce561ff https://archive.ubuntu.com/ubuntu/pool/main/f/flex/flex_2.6.4-8.2build1_amd64.deb
30ea715845a1863abd55d11e47ab91513130bf347852d4cdeae69e9d98fa795c https://archive.ubuntu.com/ubuntu/pool/main/m/m4/m4_1.4.19-4build1_amd64.deb
44f0cdc1a343303d31c55fcb3a6402cfe326adf749ec30e375e6e0c0c5f7c1f7 https://deb.debian.org/debian/pool/main/p/python2.7/python2.7-minimal_2.7.18-8+deb11u1_amd64.deb
PACKAGES

bin="$target/usr/bin"
ln -sf python2.7 "$bin/python"
ln -sf python2.7 "$bin/python2"
export LD_LIBRARY_PATH="$target/lib/x86_64-linux-gnu:$target/usr/lib/x86_64-linux-gnu"
export BISON_PKGDATADIR="$target/usr/share/bison" M4="$bin/m4"
"$bin/python2" -c 'import json, subprocess, zipfile'
"$bin/flex" --version
"$bin/bison" --version
printf '%%%%\nstart: ;\n' | "$bin/bison" -o /dev/null /dev/stdin
