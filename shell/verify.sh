#!/bin/bash
# verify.sh list FILE ARCH REPO   the package list is the one Termux signed ($KEYS: the folder with their public keys)
# verify.sh package FILE          the package is the one in that list (its entry comes on stdin)
set -euo pipefail
case $1 in
list)
	t=$(mktemp -d); trap 'rm -rf "$t"' EXIT
	curl -fsSL -o "$t/InRelease" "$4/dists/stable/InRelease"
	rings=(); for k in "$KEYS"/*.gpg; do rings+=(--keyring "$k"); done
	gpgv "${rings[@]}" --output "$t/signed" "$t/InRelease" 2> "$t/said" ||
		{ cat "$t/said"; echo "Termux's signature on the package list is wrong"; exit 1; }
	want=$(awk -v f="main/binary-$3/Packages" '/^SHA256:/{on=1;next} /^[A-Z]/{on=0} on&&$3==f{print $1}' "$t/signed")
	[ ${#want} = 64 ] && echo "$want  $2" | sha256sum -c --quiet
	echo "Package list for $3: signed by Termux" ;;
package)
	want=$(awk '/^SHA256:/{print $2; exit}')
	[ ${#want} = 64 ] && echo "$want  $2" | sha256sum -c --quiet ;;
*) exit 2 ;;
esac
