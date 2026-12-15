#!/usr/bin/env bash
# Uploads the custom plugin ZIP to the S3 bucket that MSK Connect reads custom plugins from.
#
# Usage:
#   scripts/upload-plugin.sh <release-tag> s3://<bucket>[/<prefix>]   for example v1.1.0: the release's ZIP
#   scripts/upload-plugin.sh <file.zip>    s3://<bucket>[/<prefix>]   for example a ./gradlew pluginZip build
#
# A release ZIP is checked against the SHA-256 digest GitHub shows for the asset. The object keeps the
# ZIP's file name and gets its SHA-256 as `sha256` metadata, and the upload is downloaded again and
# compared. An existing object is never overwritten: custom plugins point at an S3 key, so a new ZIP
# needs a new name. Running the script again for the same ZIP changes nothing.
#
# Needs the AWS CLI (credentials from the environment, for example AWS_PROFILE) and, for a release
# tag, the GitHub CLI (gh). Prints the object's S3 URI as the last line.
set -euo pipefail

REPO=preply/msk-connect-custom-plugin-postgres-jmx

usage() {
    sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//' >&2
    exit 2
}

sha256() {
    if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1
}

[[ $# -eq 2 && $2 == s3://?* ]] || usage
source=$1
location=${2#s3://}
location=${location%/}
bucket=${location%%/*}
prefix=${location#"$bucket"}
prefix=${prefix#/}

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

if [[ -f $source ]]; then
    zip=$source
    sum=$(sha256 "$zip")
else
    tag=$source
    asset=$(gh release view "$tag" --repo "$REPO" --json assets \
        --jq '[.assets[] | select(.name | endswith(".zip"))] | if length == 1 then .[0] | "\(.name) \(.digest)" else "" end')
    if [[ -z $asset ]]; then
        echo "Release $tag doesn't have exactly one .zip asset" >&2
        exit 1
    fi
    name=${asset%% *}
    digest=${asset#* }
    if [[ $digest != sha256:* ]]; then
        echo "GitHub shows no SHA-256 digest for $name in release $tag" >&2
        exit 1
    fi
    echo "Downloading $name from release $tag ..."
    gh release download "$tag" --repo "$REPO" --pattern "$name" --dir "$work"
    zip=$work/$name
    sum=$(sha256 "$zip")
    if [[ $sum != "${digest#sha256:}" ]]; then
        echo "SHA-256 mismatch for $name: downloaded $sum, GitHub shows ${digest#sha256:}" >&2
        exit 1
    fi
fi

key=${prefix:+$prefix/}$(basename "$zip")
uri=s3://$bucket/$key

if existing=$(aws s3api head-object --bucket "$bucket" --key "$key" --query 'Metadata.sha256' --output text 2>/dev/null); then
    if [[ $existing == "$sum" ]]; then
        echo "$uri already holds this ZIP (SHA-256 $sum)"
        echo "$uri"
        exit 0
    fi
    echo "$uri already exists with other content (sha256 metadata: $existing). Not overwriting it; give the new ZIP a new name." >&2
    exit 1
fi

echo "Uploading $(basename "$zip") to $uri ..."
aws s3 cp "$zip" "$uri" --metadata "sha256=$sum"
aws s3 cp "$uri" "$work/uploaded.zip" --only-show-errors
uploaded=$(sha256 "$work/uploaded.zip")
if [[ $uploaded != "$sum" ]]; then
    echo "The uploaded object's SHA-256 is $uploaded, expected $sum" >&2
    exit 1
fi
echo "Uploaded and verified, SHA-256 $sum"
echo "$uri"
