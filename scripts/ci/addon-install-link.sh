#!/usr/bin/env bash
# Prints the stremio:// install link the app handles for an addon manifest URL.
# https://host/manifest.json -> stremio://host/manifest.json; other values are printed unchanged.
set -euo pipefail
url="${1:-}"
case "${url}" in
  https://*) echo "stremio://${url#https://}" ;;
  http://*) echo "stremio://${url#http://}" ;;
  *) echo "${url}" ;;
esac
