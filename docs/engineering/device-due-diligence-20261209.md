# 闺蜜机实体机尽调与设备管理方案研究（2026-12-09）

状态：**单台实测证据 + 技术提案，待维护者裁决**。本记录不修改当前生产架构、不授权施工或发布。采样对象为维护者现场连接的国产板卡闺蜜机；不是 Windows 模拟器，也不代表所有供应批次。读数随运行状态变化，物理规格以采购资料/实测补齐。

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

### 本次没有证明的能力

没有测试生产非 testOnly DPC 的授予/退出、Owner 重启保留、管理程序自身升级、正式 Launcher 覆盖升级/数据与 Keystore 凭证保留、默认 HOME 持久性、第三方真实 APK 兼容、后台任务/网络/重启恢复、屏灭/Doze/厂家后台限制、长时间负载、不同批次固件。testOnly 可由 shell 移除管理员，不代表正式 DPC 可同样撤销。禁止把实验成功直接当作生产放量许可。

## 5. 建议方案：独立设备管理服务 + Launcher

**建议而非已生效的架构合同**。当前仓库 AGENTS 和开发指南仍明确普通单 APK；本提案待维护者批准后，才修改架构规则并建立工作项。产品唯一真相源为后台 [BCM 总体架构](https://github.com/sanchuang-dev/jianqu-admin/blob/dev/docs/JIANQU-ARCHITECTURE.md) 与 [应用分发 PRD V0.1](https://github.com/sanchuang-dev/jianqu-admin/blob/dev/docs/APP-DISTRIBUTION-PRD-V0.1.md)。二者当前分别承载 Launcher 升级和第三方分发，并未批准双 APK/远程卸载合同；批准后在其唯一入口统一修订，不在客户端重复定义 wire contract。

### 为什么分开

单 APK 的初期成本较低，但升级 Launcher 会终止其进程，若新版本不能启动，远程维修链也可能中断。独立管理 APK 将产品界面与安装运维隔离，具有单独恢复 Launcher 的机会；它也会有后台存活、自身升级等风险，不能承诺永远在线。保持两个模块同一 Android 仓库、一个 BCM 后台，不建独立 MDM/AI 服务。管理程序暂称 Jianqu Device Manager，非 AI Agent；正式包名待合同确定。

| Launcher | Device Manager（提案） |
| --- | --- |
| HOME、真实租赁支付、服务与生活福利 UI、启动已安装应用 | 独立 APK、原生 Device Owner、设备运行/能力上报、安装队列、结果核验 |
| 沿用现有包名 cn.sanchuang.jianqu 和生产签名 | 独立包名、长期签名及发布渠道；权限与任务最小化 |
| 继续保留普通 Launcher/用户确认安装模式 | 负责合规授权下的静默安装、覆盖升级、受管理第三方应用卸载 |
| 不因管理服务缺失而使已有正常租赁/桌面功能失效 | 不掌管支付、个人数据、聊天、健康或租赁锁机，不提供任意 shell/远控/擦除 |

### 设备身份、初始化、生命周期

- 同一个 BCM 平台资产/设备 ID，不新建平行资产库，不用硬件序列号替代身份。Launcher 与管理服务有独立、环境绑定、可撤销且作用域不同的安装实例凭证；不能复制 Launcher token、共享 UID 或跨包读取私有数据。具体配对/绑定机制先设计契约并验证资产归属，不能用包名作认证。
- 新机初始化优先 ADB 授权或供应商支持的合规预置；先查用户、账号、已有 Owner，确认现场授权与退出计划。量产不得使用 testOnly；不向已交付的未知状态设备无条件调用 dpm set-device-owner。ADB 是入库/维修工具，不是日常远程命令通道；验证后关闭不必要调试。
- 管理能力与租赁授权、欠费及个人身份相互独立；不利用 DPC 实现融资/租赁锁机或绕过同意。设备回收、管理权退出/交接必须另有可验证流程，不能承诺退出一定不需要恢复出厂。
- 管理服务存活与恢复：采用标准 Android 生命周期、持久化任务、WorkManager 等必要能力，先实际验证开机/锁屏/Doze/DuraSpeed、后台执行限制。WorkManager 周期任务并非实时推送；V1 约定轮询时延，不先引入 MQTT 或持久 socket。是否需要合规前台服务及厂商自启动配置以真机结果决定。

### 应用运营与安全

- 同一任务机制支持 Launcher 指定版本覆盖升级、第三方应用推送/更新/显式卸载。先单机再逐批推进，不用应用下架自动触发卸载。已有 PRD V0.1 明确排除强制卸载；新增受管理应用显式卸载须经产品裁决、授权和审计，不覆盖用户自装应用。
- 统一 HTTPS 下载、任务 ID、目标资产/环境/包名、批准版本及哈希、签名兼容、minSdk/ABI、大小、存储空间校验。APK 必须来自合法授权来源；完整 APK 优先，不重新签名第三方应用。只安装指定允许包与版本；禁止任意 URL、任意 shell 和系统包卸载。签名不匹配、降级、目标冲突、管理权缺失等明确失败。
- 实际安装结果取 PackageInstaller 状态及 PackageManager 查询；不以下载完成/命令已发送当成功。下载与安装状态持久化，断网/重启后重新核对系统包状态；幂等领取/回执、限次退避、取消未执行任务、未知结果先查证。安装串行；低资源机器建议初始下载并发 1，性能证据充分后可调整至现有 PRD 上限 2，避免大文件占内存。
- 普通权限 Android 11 走系统确认安装；Android 12 已有应用的免确认更新受安装来源/目标 SDK/权限等条件限制，不视为普遍静默能力。Owner 权限不足时回报原因并按用户确认降级。无障碍模拟点击、Root 等不作为产品路径。
- Launcher 远程升级保留生产包名和原长期签名，版本号单调递增，安装后核对实际版本、首次启动健康及业务配对恢复，区分安装成功与产品可用。回滚采用旧稳定代码重建更高 versionCode 的同签名修复包，并验证数据 schema 向前/向后兼容；不强行降级。
- 管理服务自己升级是独立高风险任务：保持 Owner 组件名与签名稳定，先小范围更新，升级前保存任务状态，新进程恢复后核对并回执；失联需要现场恢复通道。独立 APK 不是免故障保证。

## 6. 建议推进及验收门槛

这是工作分解建议，不是新台账；现有 APP-01～08 计划在后台 PRD 统一修订，不重复建同义工程卡。

1. **技术验证补齐**：实体机测试专用 DPC 重启/后台/自升级、生产非 testOnly Owner 初始化及退出方案（单独获准），真实 Launcher 独立覆盖升级并保持数据/凭证；不在本次尽调擅自授权长期 Owner。
2. **合同**：在 BCM 现有设备身份与 APP-01 契约中确定独立安装实例、能力上报、版本库、任务和回执、角色授权、撤销/回收边界；同步更新客户端架构约束。
3. **最小纵切**：管理服务正常运行 → 单台 TEST 设备领取 Launcher 指定高版本任务 → HTTPS 下载/验签 → 静默安装 → 新 Launcher 正常启动及凭证/租赁状态恢复 → 实际版本回执。
4. **第三方运营**：沿现有 APP-02/03/04 等切片建设应用档案、APK 元数据、生活福利展示、任务下发、合规测试 APK 的安装/升级/卸载及用户确认降级；只在受管理应用范围内卸载。
5. **实际量产门槛**：至少针对采购固件/批次、低内存/低存储/网络中断、关屏和重启、失联恢复、连续多包分发、默认 HOME、回收数据清理做验证；确认现场出厂授权 SOP 和签名备份恢复。业务租赁不受管理任务异常污染。任何测试/生产晋级单独授权。

本机 POC 证明了核心原生权限路径，不证明全量交付可靠性。建议保留 Android 11 最低支持，使用本机 Android 12 固件作为第一目标硬件，并把模拟器密度/尺寸调整为独立研发配置。未确认的物理参数、供应商支持和生产运维边界不可用推测填空。
