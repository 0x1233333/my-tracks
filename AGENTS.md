# 我的轨迹 (MyTracks)

Android 原生足迹探索与迷雾地图应用（Kotlin + Jetpack Compose + MapLibre GL + Room）。

## Agent skills

### Issue tracker

Issues and specs are tracked in GitHub Issues (`0x1233333/my-tracks`) via the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

Uses five Chinese triage labels (`待分诊`, `需补充信息`, `待AI处理`, `待人工处理`, `暂不修复`). See `docs/agents/triage-labels.md`.

### Domain docs

Single-context layout (`GLOSSARY.md` and `docs/adr/` at the repo root). See `docs/agents/domain.md`.

## Release convention

Every time a new APK build is released for testing, publish it to GitHub Releases (`0x1233333/my-tracks`) via `gh release create <tag> dist/fogtrace-debug.apk --title "..." --notes "..."` so the user can download it directly from GitHub.
