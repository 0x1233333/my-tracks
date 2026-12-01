# 我的轨迹 (MyTracks)

一款 Android 原生**足迹探索与迷雾地图**应用（Kotlin + Jetpack Compose + MapLibre GL + Room），灵感来自《世界迷雾 (Fog of World)》与 Apple Maps。

## 下载安装

前往 **[GitHub Releases](https://github.com/0x1233333/my-tracks/releases)** 下载最新版本的 `my-tracks-*.apk` 直接安装。

## 核心特性

- **原生 60fps 零漂移迷雾图层**：通过本地瓦片服务将迷雾直接接入 MapLibre 原生 `RasterLayer` 渲染管线，z0–z22 全缩放层级 1:1 锁死底图，彻底杜绝低缩放拖动不跟手与松手错位。
- **多底图源一键切换**：内置标准矢量（OpenFreeMap Liberty）、极简浅色（Positron）、暗夜矢量（Dark Matter）与卫星影像（ESRI），免 API Key。
- **防 GPS 飘移后台记录**：内置三级过滤（精度门限 ≤50m、速度/跳跃门限 >300 km/h 自动断段重锚、静止防抖动），轨迹按段独立绘制，绝不把异常跳点拉直线污染迷雾。
- **历史数据兼容导入**：完整兼容《世界迷雾 (Fog of World)》原生备份、旧版 `.fgb` 瓦片及 `.zip` 压缩包一键导入。
- **探索护照与足迹时间轴**：基于内置离线地理库（中国 34 省 / 385 市 / 3,241 区县）计算精确纬度加权探索面积与等级；按日汇总行程里程与段数。
- **WebDAV 云同步**：支持 Nextcloud / 坚果云 / Alist 等标准 WebDAV 服务器备份迷雾瓦片。
- **全屏沉浸毛玻璃 UI**：100% 全屏无底栏地图、左上角等级徽章、右上角一体化工具条、底部脉冲录制键，自动跟随系统深浅色。

## 本地构建

本工程提供一体化构建脚本（自动处理非 ASCII 路径并在构建前运行单元测试）：

```bash
./build.sh check   # 运行单元测试 + 构建 Debug APK -> dist/fogtrace-debug.apk
./build.sh test    # 仅运行单元测试
./build.sh debug   # 仅构建 Debug APK
```

## 技术栈

- **语言与 UI**：Kotlin 2.1 + Jetpack Compose (Material 3)
- **地图引擎**：MapLibre GL Android SDK 13.6.1
- **本地存储**：Room (SQLite) + 稀疏 64×64 块位图瓦片（`.ftg`）
- **最低系统要求**：Android 8.0 (API 26)
