# mock-media

Regenerates the demo-mode assets in `app/src/main/assets/mock` (lesson videos and ad creatives as HLS in two
qualities, playlists with ads in many forms, captions, thumbnails, VAST/VMAP, mock API responses) and copies test
fixtures to `adguard/src/test/resources/fixtures`.

```
python3 generate_mock_assets.py ../../app/src/main/assets/mock --fixtures ../../adguard/src/test/resources/fixtures
```
Needs ffmpeg with drawtext and an H.264 encoder (libx264 or libopenh264). Fonts: DejaVu (set FONT_DIR if needed).
