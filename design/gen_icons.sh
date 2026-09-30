#!/bin/bash
# Generate launcher icon assets from the brand logo (design/spark-logo.jpg).
# Output: adaptive foreground/background (API 26+) and legacy mipmap PNGs.
set -u
SRC="spark-logo.jpg"
RES="../app/src/main/res"
TMP="./tmp_icons"
rm -rf "$TMP"; mkdir -p "$TMP"

convert "$SRC" -fuzz 6% -transparent white "$TMP/logo.png"
convert "$TMP/logo.png" -trim +repage "$TMP/logo_trim.png"

# --- 1) Adaptive foreground: 108dp canvas, artwork fitted into 66dp safe zone.
# Foreground px sizes per density (108dp canvas).
for spec in "mdpi:108" "hdpi:162" "xhdpi:216" "xxhdpi:324" "xxxhdpi:432"; do
  dpi="${spec%%:*}"; size="${spec##*:}"
  inner=$(( size * 66 / 108 ))
  mkdir -p "$RES/mipmap-$dpi"
  convert "$TMP/logo_trim.png" -resize "${inner}x${inner}" \
    -background none -gravity center -extent "${size}x${size}" \
    "$RES/mipmap-$dpi/ic_launcher_foreground.png"
done

# --- 2) Legacy (pre-API 26) square launcher icons: 48dp baseline.
for spec in "mdpi:48" "hdpi:72" "xhdpi:96" "xxhdpi:144" "xxxhdpi:192"; do
  dpi="${spec%%:*}"; size="${spec##*:}"
  mkdir -p "$RES/mipmap-$dpi"
  convert "$TMP/logo_trim.png" -resize "${size}x${size}" \
    -background none -gravity center -extent "${size}x${size}" \
    -define webp:lossless=true \
    "$RES/mipmap-$dpi/ic_launcher.webp"
done

# --- 3) Legacy round launcher icons: artwork scaled into a circle-safe area.
for spec in "mdpi:48" "hdpi:72" "xhdpi:96" "xxhdpi:144" "xxxhdpi:192"; do
  dpi="${spec%%:*}"; size="${spec##*:}"
  inner=$(( size * 9 / 10 ))
  mkdir -p "$RES/mipmap-$dpi"
  convert "$TMP/logo_trim.png" -resize "${inner}x${inner}" \
    -background none -gravity center -extent "${size}x${size}" \
    -define webp:lossless=true \
    "$RES/mipmap-$dpi/ic_launcher_round.webp"
done

echo "=== generated ==="
ls -1 "$RES"/mipmap-*/ic_launcher*.* 2>/dev/null
