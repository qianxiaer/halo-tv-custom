# HaloTV 4.0 source

HaloTV is a derivative of [Aerial](https://github.com/pengchujin/aerial-tv), not an official upstream release. Original copyright and MIT license are retained; see LICENSE and NOTICE.md.

This archive contains the Standard / Guard (`app/`) and Lite (`lite/`) source, resources, host-side tests and tooling for the official 4.0 release. Independent distribution is the default. Standard/Guard use `app.halotv.launcher`, code 315; Lite uses `app.halotv.launcher.lite`, code 160.

## Build

Use JDK 17 and Android SDK 36. Set the local Android SDK location through `local.properties` or your environment. Release signing is private and excluded. For your own builds, create `local/independent-signing.properties` with `storeFile`, `storePassword`, `keyAlias`, and `keyPassword` pointing to your own keystore; never commit it. A build signed with another key cannot replace an official installation.

```
./gradlew :app:assembleStandardRelease :app:assembleGuardRelease :lite:assembleRelease
./gradlew :app:testStandardDebugUnitTest :app:testGuardDebugUnitTest :lite:testDebugUnitTest --no-parallel --max-workers=1
```

Use the existing independent signing configuration for an upgrade with the same certificate. Without that configuration the local build falls back to the debug key. The old 3.2.x release notes are historical. See docs/ARCHITECTURE.md for source navigation and docs/HALOTV-PERMISSIONS.md for feature permissions. Upstream Aerial installer scripts require an explicit opt-in. Use tools/halo-guard.sh for the independent HaloTV desktop guard.

[Website](https://halo-tv.pages.dev/) · [Releases](https://github.com/Null9797/halo-tv/releases)

## 迁移说明（2026-12-28）

本仓库由自建 Gitea（personal/halo-tv-custom，master 分支）迁移到 GitHub，连接器快照推送只包含文本文件：完整 git 历史保留在 Gitea 备份中；124 个二进制文件未迁入，包括应用图标、横幅、字体（inter.ttf / outfit.ttf）、音效、图片素材、测试证书（.der）和 `gradle/wrapper/gradle-wrapper.jar`。补回 `gradle-wrapper.jar` 之前 `./gradlew` 无法运行，图标/字体缺失时 Android 构建也会失败，需从 Gitea 备份或本机原仓补齐二进制文件后再构建。`.github/workflows/android-check.yml` 因连接器无 workflows 权限未能迁入（单独推送实测 403），需仓库所有者手工添加该文件（内容在 Gitea 备份中）；其触发方式为 pull_request / 手动触发。
