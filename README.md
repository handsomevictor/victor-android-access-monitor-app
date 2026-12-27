# Watchful（访问监控）

> 0.1.1 和更早的版本叫 Access Monitor。包名、仓库名和下载的文件名没有变。

一个只读的 Android App：告诉你手机上每个 App 拿了什么权限、实际访问了什么敏感数据、在后台传了多少流量，以及和上次比有什么变了。

- **只看，不动。** 不卸载、不停用、不改任何 App 的权限，也不改系统设置。
- **数据只在手机上。** 没有账号，没有云，没有统计，没有广告，没有 Google 服务。
- **宁可少报，不可误报。** 事实全部给你看，但只有把握大的情况才算“提示”。
- **省电。** 没有常驻后台。每 6 小时在手机空闲时拍一次快照，全天耗电目标不超过 0.5%。

> 状态：第一个版本已发布，在 [Releases](https://github.com/handsomevictor/victor-android-access-monitor-app/releases/latest) 下载，安装方法见下面的“安装”。还在继续开发。
>
> English: a read-only Android app that shows which permissions every app holds, what sensitive data it actually accessed, and how much it uploads in the background. Everything stays on the phone. Download the signed APK from [Releases](https://github.com/handsomevictor/victor-android-access-monitor-app/releases/latest) (Android 14 or newer). Still under development; an English README comes with the 1.0 release.

## 安装

需要 Android 14 或更新的手机。App 不在应用商店里，安装包在这个仓库的发布页。

1. 用手机的浏览器打开 [发布页](https://github.com/handsomevictor/victor-android-access-monitor-app/releases/latest)。
2. 在 Assets 里点 `access-monitor-<版本号>.apk`，下载。
3. 点开下载好的文件。系统提示“不允许安装未知来源的应用”时，点“设置”，给浏览器打开“允许安装”，再返回。
4. 点“安装”，装好后打开，跟着四步引导走。

- 也可以用电脑装：手机打开 USB 调试，连上电脑，运行 `adb install access-monitor-<版本号>.apk`。
- 引导第 2 步的开关打不开（灰的，或者提示“受限制的设置”）时：打开访问监控的“应用信息”，点右上角的三个点，选“允许受限制的设置”，再回来打开开关。Android 15 及更新的系统对不是从应用商店安装的 App 都这样。
- 引导的第 3 步（访问记录）要在电脑上运行一条 ADB 命令，只需要一次。没有电脑可以跳过，其他功能照常用。
- 以后的更新在 App 的 设置 → 更新 里。
- 详细的步骤、怎么核对安装包是不是原版，见 [使用说明的“安装”](docs/USER_GUIDE.md#安装)。

## 它想解决的三件事

1. **权限关了，App 却还在访问。** 比如你关掉了某个 App 的相机权限，系统却记录了它之后的访问。
2. **App 走旁路了解你。** 读已装应用列表、读剪贴板、读相册、用无障碍、读通知、扫描 Wi-Fi 和蓝牙。
3. **内置服务定时往外发数据。** 厂商和运营商预装的服务，在你没用手机的时候规律地上传。

它**查不到**的东西也写清楚了，见 [使用说明的“查不到什么”](docs/USER_GUIDE.md#它查不到什么)。

## 从哪里看起

| 你想知道 | 看这里 |
|---|---|
| 这个 App 是干什么的，怎么用，查不到什么 | [`docs/USER_GUIDE.md`](docs/USER_GUIDE.md) |
| 代码是怎么组织的，申请了哪些权限，会连哪些主机 | [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) |
| 每个版本改了什么 | [`CHANGELOG.md`](CHANGELOG.md) |
| 怎么构建、怎么跑测试 | 下面的“给开发者” |

## 目标设备

- 主要在 Android 17（API 37）上开发和测试。
- 最低支持 Android 14（API 34）。在 Android 14 上的验证排在 1.0 发布前。
- 在 GrapheneOS 这类可以关掉 App 联网权限的系统上也要能用：App 在没有网络权限时必须完整工作。

## 给开发者

- 需要: JDK 25 和 Android SDK（平台 37）。
- 所有命令从仓库根目录运行。Gradle 一律通过 `scripts/gw` 运行: 它把 Gradle 和 Android 工具的缓存放在仓库文件夹内，不动电脑上的其他位置。

```bash
scripts/gw :app:assembleDebug   # 构建调试版
scripts/test.sh quick           # 日常检查，约 2 分钟
scripts/test.sh extensive       # 全部电脑上的测试，发布前由 CI 跑
```

- 推送 `v*` 的 tag 时，GitHub Actions 跑全部测试、签名并创建 Release（`.github/workflows/release.yml`）。
- 代码注释里提到的 `docs/SPEC.md`、`docs/TESTING.md`、`docs/DATA_SOURCES.md`、`docs/DESIGN.md`、`docs/RELEASE.md` 是内部的设计文档，不在这个仓库里。

## 许可

MIT，见 [`LICENSE`](LICENSE)。
