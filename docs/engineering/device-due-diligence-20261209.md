# 闺蜜机实体机尽调与设备管理方案研究（2026-12-09）

状态：**单台实测证据 + 后续架构裁决（APP-OPS-02）**。本记录不修改当前生产架构、不授权施工或发布。采样对象为维护者现场连接的国产板卡闺蜜机；不是 Windows 模拟器，也不代表所有供应批次。读数随运行状态变化，物理规格以采购资料/实测补齐。

## 1. 硬件与固件基线

| 项目 | 实测/读数 | 解释 |
| --- | --- | --- |
| Android | 12，API 31 | 项目仍保留 Android 11 / minSdk 30 兼容 |
| Manufacturer / brand | alps / alps | 联发科平台通用标识，并非供应商正式型号 |
| Model / device / board | k69v1_64_k419 | 系统属性，不等于面板或整机 SKU |
| SoC | ro.board.platform=mt6768；ro.soc.model=MT6769；MediaTek | 不凭此断言具体商业芯片型号 |
| CPU | 8 核（0–7 在线）；6 核最高 1.8 GHz，2 核最高 2.0 GHz | sysfs 标示上限，不是持续运行频率 |
| ABI | arm64-v8a, armeabi-v7a, armeabi | ARM64，可兼容部分 32 位 APK；逐包检查 |
| GPU | ARM Mali-G52 MC2，OpenGL ES 3.2 | SurfaceFlinger 报告 |
| 内核 | Linux 4.19.191，aarch64，构建时间 2025-05-08 | uname |
| 固件 | user / release-keys；ro.debuggable=0；ro.secure=1 | 不是 userdebug；未取得或验证 root |
| 安全补丁 | 2025-03-05 | 截至本次调查已较旧，需确认厂家补丁维护计划 |
| Build fingerprint | alps/vnd_k69v1_64_k419/k69v1_64_k419:12/SP1A.210812.016/1rck61v164bspP16:user/release-keys | 本次 POC 的固件归属 |
| 内存 | MemTotal 3,919,756 KiB ≈ 3.74 GiB；约 4 GB 级设备 | 不是采购 BOM 证明 |
| 可用内存 | MemAvailable 约 1.75 GiB（采样 1,839,580 KiB） | Termux/DC 和系统正在运行；非空载/峰值基准 |
| Swap | 2,155,860 KiB，总计约 2.06 GiB；当时可用 1,353,812 KiB | 未确认具体 swap 后端，不宣称全部是 zram |
| 存储 | df 读数 104G，已用 6.6G，可用 97G | 设备报告的 data/共享存储视图；不等同 eMMC 标称容量、物理分区或实测吞吐 |
| 供电 | battery dump: AC powered=true, present=false, level=100, temperature=250 | 系统报告，不据此判定有实际电池；deviceidle 报 mCharging=false，不能依赖充电状态决定所有任务 |
| 网络 | Wi-Fi 连接、Android 12 无线 ADB 已实测 | 不能据此确认长期网络稳定性、以太网/蜂窝实装、下载速度 |
| 外设 | PackageManager 声明 Wi-Fi/BT/BT LE、touchscreen/multitouch、USB host、摄像头（前置/自动对焦等）、麦克风、telephony、多种 sensor | 仅固件声明，未逐个验证物理外设或可用性 |

Termux DC 在普通应用 UID/SELinux untrusted_app 下运行。通过设备维护者同意的无线 ADB 配对获得 shell UID 2000 后执行系统只读调查和下述独立 POC；不是 root。不记录配对码、序列号、IP 或设备凭证。

## 2. 屏幕与 Launcher UI 设计基线

| 项目 | 本机实测 |
| --- | --- |
| 原生显示模式 | 1080 × 1920 px，60 Hz，内置显示，16:9 |
| 调查时方向 | rotation=1，横屏实际 1920 × 1080 px |
| Android 逻辑 density | 240 dpi（hdpi，1dp=1.5px）；wm 无额外 override |
| 横屏逻辑全屏 | 1280 × 720 dp |
| 应用可用区域 | dumpsys display：1920 × 1008 px（约 1280 × 672 dp） |
| Resource configuration | sw720dp-w1280dp-h648dp-large-long-land-hdpi；1920x1008-v31 |
| 物理 DPI 报告 | xdpi=160、ydpi=160；可能是厂商默认值，不作为真实面板密度 |
| 物理屏幕英寸/宽高/外壳尺寸 | **待尺量或供应商规格确认**；不得把系统 160dpi 换算出的英寸写作实测 |
| 触控 | 系统声明内部触屏、多点触控，input dump 有 DIRECT mapper；未验收触控精度/边缘/多点数 |
| 旋转与字体 | accelerometer_rotation=1，user_rotation=0；font_scale 未显式设置（null） |
| HDR | 系统无支持类型；不可当作 HDR 屏 |

UI 验收建议：使用 1920×1080、density=240 的横屏配置复现该机，并保留竖屏/不同分辨率回归；注意系统栏与实际内容高度，不以纯像素截图替代 dp 布局。触控尺寸、长辈字号、列表滚动、扫码距离、屏幕反光与实际观看距离需在实体机验收。不要为了匹配旧模拟器而修改用户机器的 wm size/density。

## 3. 系统管理与厂商差异

- 系统特征 android.software.device_admin / android.software.managed_users 存在，device_policy 服务实际运行且 mHasFeature=true。
- com.android.managedprovisioning、com.android.packageinstaller、原生 PackageManager 存在；dpm help 支持 set-device-owner、list-owners、remove-active-admin。
- 本机已完成初始设置（device_provisioned=1、user_setup_complete=1）。实验前只有 User 0、系统账号计数 0、no owners。故本机实际验证了无需恢复出厂的 ADB 授权路径；不能推断已登录系统账号、已有 Owner、多用户设备或其他固件必然相同。
- 现行默认 HOME 是 com.fise.dmseries/.ui.main.HomeActivity，预装路径 /system/app/FiseOS，versionName=1.0_20250506、versionCode=25050616、targetSdk=34，系统包旗标含 SYSTEM、DEBUGGABLE。另有 com.android.launcher3。当前查询未发现见趣生产 Launcher。本机不能用模拟器支付成功截图充当实际 HOME/替换验收。
- 固件存在 com.abupdate.fota_demo_iot、MediaTek DuraSpeed、AutoBootService、CapCtrl 等组件。是否能影响后台保活、是否开放可信安装/自启动接口仍未知；不调用未公开接口，不把厂商 FOTA 当作我们的 APK 更新服务。
- 实测无需 Google Play/GMS/Google 企业注册服务完成 ADB 授权与三项 PackageInstaller 操作。生产初始化仍需设备归属和用户知情授权；若采用企业扫码注册需另验其具体固件支持及适用政策。
- 没有发现可直接依赖的厂商静默安装 SDK；原生路径已通过本次 POC，暂不需要它。供应商应补充 BOM、固件版本/安全维护、量产初始化、默认 HOME/后台策略、售后恢复能力及屏幕物理尺寸。

## 4. 真实实体机 POC（2026-12-09 10:47，UTC+8）

### 实验物

Windows 隔离目录 E:/Jianqu-Android-Test/owner-poc-20261209；未修改生产源码或签名。使用 Android SDK 35 build-tools、JDK 17、aapt2/javac/d8/apksigner 构建独立测试管理 APK，包含 DeviceAdminReceiver、受 android.permission.DUMP 限制的实验广播接收器及非导出的 PackageInstaller 结果接收器；内置两个仅用于本次测试的无代码样本 APK。

- 管理包：cn.sanchuang.jianqu.ownerpoc，明确 android:testOnly=true，minSdk 30/targetSdk 33。
- 样本包：cn.sanchuang.jianqu.ownerpoc.sample，versionCode 1 和 2，同一临时实验签名。
- 管理 APK：25,286 bytes；SHA-256 e586e7be170fc3c49fc0419f760fae87ae34cceed2a0a979315e16316aa4fb23。
- 实验签名证书 SHA-256：7b37e44201bfa6d6ab5e4035015d3a23850f3c6f572f2871dcb8f5f0441ba8cc。
- 复制到 Termux 后核对大小及 SHA-256；未使用任何正式密钥。不把试验 APK、临时签名材料或脚本中的控制入口用于生产。

### 实际系统证据

| 操作 | 系统回执/独立检查 | 结论 |
| --- | --- | --- |
| adb install -t 实验管理包 | Success | 安装成功 |
| dpm set-device-owner --user 0 cn.sanchuang.jianqu.ownerpoc/.Admin | Success；list-owners 返回 User 0, DeviceOwner, Affiliated | 原生 Owner 权限有效 |
| 由 DPC 使用 PackageInstaller Session 首次安装样本 | 10:47:31.028 status=0 INSTALL_SUCCEEDED；dumpsys package versionCode=1 | 无人工确认安装成功 |
| 由 DPC 覆盖升级样本 | 10:47:32.583 status=0 INSTALL_SUCCEEDED；versionCode=2/versionName=2.0 | 无人工确认覆盖升级成功 |
| 由 DPC 调用 PackageInstaller.uninstall | 10:47:34.231 status=0 DELETE_SUCCEEDED；包列表不再有样本 | 无人工确认卸载成功 |
| dpm remove-active-admin --user 0 对 testOnly 组件撤销 Owner | Success: Admin removed；no owners | 已撤销实验权限 |
| 卸载实验管理包；重新核对 | Success；no owners；无 ownerpoc 包 | 实验已恢复管理身份/包状态 |

样本安装、更新、卸载由 DPC 应用调用 Android API，不是 adb install/uninstall 冒充静默能力。ADB 仅用于实验初始化、触发受限操作、读取系统证据和清理。安装请求设置 USER_ACTION_NOT_REQUIRED；系统返回真实成功，无用户确认分支。无 Root、刷机、恢复出厂，无真实业务交易。后续只读调查再次观察 no owners。

### 可复核方式

以下为读数与复核命令，使用已授权的 ADB 且指定当前实体机，不在用户未授权的设备上操作：

```sh
adb shell getprop ro.build.fingerprint
adb shell wm size
adb shell wm density
adb shell dumpsys display
adb shell am get-config
adb shell cat /proc/meminfo
adb shell pm list features
adb shell dpm list-owners
adb shell pm list users
adb shell dumpsys account | grep 'Accounts:'
adb shell dumpsys package com.fise.dmseries
adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
adb logcat -d -s JQOwnerPOC:I '*:S'
```

logcat 为易失证据，本节保存当时观测回执；管理包源和构建物暂留上述 Windows 隔离目录，未纳入产品源码；不是永久可访问的 CI 产物。禁止收集或提交完整账户/设备唯一标识、配对秘密、业务凭证。复现实验前另行确认设备归属与可撤销路径。

### 10:47 首次实验没有证明的能力

没有测试生产非 testOnly DPC 的授予/退出、Owner 重启保留、管理程序自身升级、正式 Launcher 覆盖升级/数据与 Keystore 凭证保留、默认 HOME 持久性、第三方真实 APK 兼容、后台任务/网络/重启恢复、屏灭/Doze/厂家后台限制、长时间负载、不同批次固件。testOnly 可由 shell 移除管理员，不代表正式 DPC 可同样撤销。禁止把实验成功直接当作生产放量许可。

## 5. 维护者架构裁决与后续实测（2026-12-09）

首次尽调曾提出独立 Device Manager APK 以隔离 Launcher 升级失败风险。该提案已由维护者明确撤回，**不得作为实施路线**；历史提案可在本 PR 的原始提交中查阅。当前只建设设备应用远程运维，不做 MDM，保持一个 BCM、一个 Launcher APK、一个 :app，不增加第二身份或守护进程。采用 Android 官方 DevicePolicyManager/DeviceAdminReceiver、PackageInstaller/PackageManager、WorkManager（05 兼容后锁版）及已有 OkHttp、Serialization、Keystore。普通非管理设备仍可运行；系统权限不足时只允许正规确认路径或明确受限。产品、权限、任务和 wire 的唯一正式入口在后台 [总体架构](https://github.com/sanchuang-dev/jianqu-admin/blob/dev/docs/JIANQU-ARCHITECTURE.md)、[应用分发与远程运维 PRD](https://github.com/sanchuang-dev/jianqu-admin/blob/dev/docs/APP-DISTRIBUTION-PRD-V0.1.md)、[设备 API V1 §9](https://github.com/sanchuang-dev/jianqu-admin/blob/dev/docs/DEVICE-API-V1.md#9-设备应用远程运维扩展app-ops)；当前契约 PR [BCM #45](https://github.com/sanchuang-dev/jianqu-admin/pull/45)。客户端不复制 wire 规则。

### APP-OPS-01 三轮独立实验

| 轮次 | 实际证据 | 结论 |
|---|---|---|
| 1，Android 12 实体机 | [原始记录](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/83#issuecomment-7540456818)：v1 自身提交 session，系统 INSTALL_FAILED_TEST_ONLY，版本仍为1；已撤销、清理 | 目标 testOnly APK 不能走普通 PackageInstaller 安装 |
| 2，Android 11 独立模拟器 | [原始记录](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/83#issuecomment-7540520816)：非 testOnly 同签名自更新；新进程、HOME、Owner、Keystore、原任务及重启恢复；直接 shell 撤销非 testOnly Owner 被拒绝，实验自身调用废弃测试 API 退出 | 核心机制可行，不能外推生产退出 |
| 3，Android 11 模拟器与 Android 12 实体机 | [原始记录](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/83#issuecomment-7540810510)：v1 为 testOnly，目标 v2 无 testOnly；真机 versionCode=2，新进程 MY_PACKAGE_REPLACED、原任务/凭证/HOME/Owner 保留，实验身份安全撤销且恢复原厂 HOME；模拟器重启通过 | 真机核心自升级已验证；混合身份只用于实验，不进入正式交付 |

维护者接受 [APP-OPS-01 #83](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/83) 为完成技术可行性验证。复现源码、脚本和日志在三轮 Issue 记录所列 Windows/Termux 隔离目录；非正式产品构建、不使用生产签名。保留首次实验原始事实，不用后续结果改写其未验证边界。

### 仍需验证的实际产品边界

单 APK 自升级仍有进程退出、坏版本不能恢复的风险；持久化原任务、校验目标版本、新进程健康回执、有限重试及未知状态是产品门槛，不以下载或系统安装回调等同成功。签名不匹配或降级禁止，修复版本需以同签名更高 versionCode 构建并验证兼容性。正式 Launcher 与稳定签名、实体机整机重启、正式 Owner 初始化/退出、厂商后台限制、回收数据清理、现场救援仍待 [APP-OPS-07](https://github.com/sanchuang-dev/jianqu-admin/issues/44) 实际联合验收。真机重启因没有独立可靠的远程清理连接而未执行。不得用 testOnly 撤销成功或废弃 clearDeviceOwnerApp 测试行为承诺生产安全退出。无授权不恢复出厂、不动生产设备。任务顺序唯一来源为 [APP-OPS #39](https://github.com/sanchuang-dev/jianqu-admin/issues/39)。
