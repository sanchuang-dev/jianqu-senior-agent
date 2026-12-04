# Launcher 构建身份与业务运行环境设计

2026-12-04 更新｜本文是 Launcher 环境设计与工程依赖顺序的单一入口；Issue 负责工作项合同与结果，PR/CI/设备记录负责证据，不在本文复制任务台账。当前保持 feat/jq-product-client 与 Windows 原模拟器现场；ENV-01 已合入 dev，ENV-02 已合入 dev，ENV-03A 实施合同见 #52。相关合同 [JQ-015](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/46)、[JQ-016](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/47) 为现有原型边界；[支付预研](../product/wechat-native-payment-research.md) 为后续接口参考，不是支付实施授权。

## 1. 已确认矩阵

| 构建身份 | 初始业务环境 | 可选环境 | 应用 ID | 可写本地 Mock |
| --- | --- | --- | --- | --- |
| Dev | MOCK | MOCK / TEST / PROD | cn.sanchuang.jianqu.development | 仅 MOCK |
| Test | TEST (Proto) | 固定 | cn.sanchuang.jianqu.test | 无 |
| Prod | PROD | 固定 | cn.sanchuang.jianqu | 无 |

Dev 首次启动默认 MOCK，保存最后一次合法选择；Test 与 Prod 不读取 Dev 的运行环境设置，不提供切换入口。TEST 后台默认服务端模拟支付，真实订单、持久化和履约；PROD 后台执行真实微信支付及正常鉴权。Dev 连接 PROD 时允许正常商业流程，不具有额外授权；真实资金联调另行授权。天气及 Android 系统能力不受公司业务环境选择影响。

源代码分支仍遵循组织 feat/* -> dev -> test -> prod；客户端构建身份与当前连接的后台环境不等于代码分支。生产后台发布只允许既定生产发布流程。Dev APK 是内部研发包，不用于交付客户。

## 2. 现状与最小改造

当前 dev 基线为 [7334874](https://github.com/sanchuang-dev/jianqu-senior-agent/commit/733487456ff7e2988946dac7f9a95d140511ff87)，已通过 [PR #48](https://github.com/sanchuang-dev/jianqu-senior-agent/pull/48) 整合 ENV-01 与此前 Launcher、租赁和应用目录成果；历史 #41/#43 已被吸收。ENV-02 实现：已有 EnvironmentSession、EnvironmentSelection、requestRefresh/close、generation 校验、single-flight、开发环境切换和 src/demo 源集隔离。随后 ENV-03A/B 已由 PR #53/#55 合入真实设备认证与准入传输；缺失或无效地址仍 fail-closed。此前本地 HEAD 1e504b0 与远程 3c0424f 内容一致；直连恢复后以同一文件树的 dev 7334874 对齐提交基线，保留原工作分支，不强推。

选择最小改造：沿用现有 buildTypes/sourceSets，而非为三种构建身份另建 flavor 组合矩阵。运行环境是 Dev 的运行时选择，不是 Gradle flavor。此处调整上一轮初步 flavor 建议，以保留已有安装身份与脚本。

- 保留 localDevelopment 构建任务及应用 ID，作为 Dev；独有 Mock 实现和环境选择 UI。
- 新增 protoTest 构建类型（建议继承 debug 的开发签名配置但独立 ID .test），固定 TEST；不含 Dev Mock 源集；不要把 app/src/test 单元测试目录用作业务环境源集。
- release 作为未来 Prod，移除其 preview sourceSet 映射，绑定 PROD 真实接口；先禁止商用发布直至可信准入、Mock 清理、稳定签名与真实联调证据具备。
- debug 保留历史公开 Preview 作为过渡兼容（非第四种业务环境、不可切换真实后端，明确演示身份）；现有 release-demo.yml 只发布原型。正式商用发布前另立迁移合同，停止公开 Preview 使用正式 ID 的新增交付，核对已装旧包签名与覆盖升级路径；不能默默将历史原型转换成 Prod，也不能承诺不同签名覆盖安装。新内部 Test 与 Dev 可并存，用户需选择对应默认 HOME。
- Gradle 注入两套固定 HTTPS API base URL（如 JIANQU_TEST_API_BASE_URL、JIANQU_PROD_API_BASE_URL，名称为建议），非秘密；Dev 使用二者，Test/Prod 只消费各自地址。现阶段未配置时显示“后台未配置”，不得使用示例域名或偷偷降级；准备正式发布时必填并验证 HTTPS/非本地地址/与部署环境一致。密钥或商户配置不注入 APK。不开放任意 URL 编辑，不使用不安全 TLS 信任或 cleartext 例外。

## 3. 运行时所有权与目录

一个应用级业务环境会话（建议 environment/EnvironmentSession），只由它持有环境选择、配置、当前服务实例、环境代次和关闭动作；Activity 不持有永久绑定旧环境的 provider。仅创建真实有消费方的接口，不构建通用 DI 框架、插件体系或多模块。

建议目录（按真实职责增量，名称可以在施工中微调）：
- main/.../environment/：RuntimeEnvironment（MOCK/TEST/PROD）、环境配置/合法性纯逻辑、会话及数据命名规则；构建身份通过编译源集提供，不是可写 preference。
- main/.../admission/：复用 DeviceAccess / DeviceAccessSource / LeaseCheckout / LeaseGateView；拆出开发 UI 控制与网络状态；LauncherActivity.admit() 仍是唯一 HOME 判定点。
- main/.../network/：业务 API 传输和真实 Remote 状态源；仅按接口实际需要引入网络依赖，统一认证、超时、取消、错误分类。TEST/PROD 共享实现，不能复制两套客户端。
- localDevelopment/.../：复用 LocalDeviceAccess、LocalCheckout、Mock 控制及环境选择 UI；保留 existing local_admission_scenarios 作为 MOCK 专属旧数据，不迁移为真实凭证。
- protoTest/.../、release/.../：各自固定环境装配；debug 继续专属 preview 装配，明确演示限制。

建议会话接口：currentEnvironment、currentGeneration、currentServices、switchEnvironment(target)。合法选择由构建身份白名单控制；只有 Dev 可提交切换。会话变化由主线程观察者通知，旧实例可 close/cancel。所有回调携带发起时的 generation 和环境，接收前验证仍属于当前会话。无需引入依赖注入框架。

## 4. 切换与准入生命周期

Dev 在现有开发调试入口提供“运行环境”，HOME 与租赁 gate 均可进入；不另建普通用户的全局设置入口。Mock 场景控制与运行环境选择分开，只有 Dev+MOCK 显示模拟结果按钮。Dev 进入 TEST/PROD 后仍保留切换返回入口，显示持续环境标识，PROD 选择确认提示真实数据及资金；普通 Test/Prod 无入口。使用现有 Token，横竖屏可用。

切换步骤：选择 -> 检查配置和合法性（缺地址不进入该环境）-> 若支付正在提交/等待确认，禁止直接切换，先退出/明确保留待确认订单并确认服务端状态；结果不明不能宣称取消成功 -> 停止旧会话轮询、网络和观察者，推进 generation -> 保存新环境，构造目标会话 -> 清除旧 UI/历史栈和暂态状态（不删除其他环境凭证、订单）-> 显示 CHECKING -> 重新检查设备准入 -> 由同一 admit() 渲染 HOME 或 gate。可重建 Launcher Activity，而非强制杀进程或重启设备；重建后读取应用级会话，不能恢复旧 settings_open 绕过 gate。配置缺失时保留原环境并解释错误；配置正确但后台不可达时留在目标环境并展示失败，不回退 MOCK。取消客户端请求不会取消服务器已创建的订单/支付；返回旧环境后按原单号恢复状态。

DeviceAccessSource.current() 应只读内存快照；真实 refresh 改为异步请求（生命周期可取消、主线程交付结果），不得让 onResume/onBack/admit 在 UI 线程同步访问网络。admit 只消费当前 generation 的可信快照；冷启动未确认 -> CHECKING；服务端返回未注册/未租赁/到期需区分并可提示，网络失败无可信凭证 -> OFFLINE_BLOCKED。当前没有真实离线签名凭证，Remote 不产生 OFFLINE_VALID；不使用 PREVIEW_UNENFORCED 或上次 MOCK ACTIVE 解锁。后续签名离线策略独立设计。有效快照的有效性/过期策略随真实租约契约确定；生命周期刷新做 single-flight，旧响应不得覆盖新环境或较新状态。LeaseCheckout 的异步提交和查询契约随后台接口确定；第一阶段不伪造真实网络请求。

## 5. 数据、安全与历史能力

所有公司业务数据按环境命名空间隔离（包括设备注册 ID、认证凭证、租赁、订单、权益、缓存、后续用户/聊天/健康数据）。选择器只保存环境枚举。真实设备凭证按环境分别注册、签发和恢复；物理设备概念不等于可信设备身份，具体硬件标识、设备注册与换机契约由后台确定，不擅自采集受限硬件 ID。凭证安全存储方案（Android Keystore 加密保护及服务端撤销）随设备认证卡实施；不得用普通 SharedPreferences 保存长期明文凭证。UI 主题、天气城市等非业务设置可共享。日志仅保留环境、脱敏请求 ID/错误码，不记录 token、完整支付二维码或敏感资料。

服务端必须验证环境隔离与设备权限（独立数据库/凭证发行方/密钥、订单与支付回调配置）；客户端环境标识不是认证，Dev 无生产权限绕过。Proto 由服务端模拟渠道确认并走统一履约；不得连接生产支付商户回调或伪造微信通知。生产请求不得接受测试专用接口或模拟授权。Mock 不能访问公司真实业务 API，独立天气仍可联网。

旧 DemoActivity 本地租赁及模拟付款、静态 qr_rental_demo 等是明确历史能力。保留历史 Preview 及 Dev+MOCK 原型体验；在 Dev+TEST/PROD、固定 Test/Prod 中关闭旧模拟商业入口并展示未接入/待接入（或真实对应功能），不得在远程环境以假成功填补尚未建设的能力。生产构建应通过源集/依赖隔离移除可写模拟业务实现和控制；不能仅依赖隐藏按钮或 R8。其他历史业务原型同样审查，不在本环境基础设施卡实施真实 SOS、AI 或家人通话。未接通能力明确不可用，保留可靠求助提示。

## 6. 工程切片与跨端依赖

| 工程包 | 目标与依赖 | 当前工程事实 / 下一验证 |
| --- | --- | --- |
| [ENV-01 #49](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/49) | 构建身份、固定环境、地址白名单与拒绝准入 | 已经 #48 集成 dev；本地四变体验证及 Test 拒绝准入有证据，Issue 验收/关闭按组织规则独立决定 |
| [ENV-02 #50](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/50) | Dev 切换、会话代次、Mock 源集与数据边界；不依赖后台接口 | 已通过 [PR #51](https://github.com/sanchuang-dev/jianqu-senior-agent/pull/51) 合入 dev 8825e5a；四变体 test/lint/assemble 通过（各 24 项，共 96 项）；三环境切换、重启、缺地址、待付款拒绝及 Mock 恢复通过；固定 Test/Prod APK 未含可写准入 Mock、DemoRentalPrefs、演示二维码。已补 HTTPS origin 约束与独立求助指引，完成 Preview/Dev/Test 关键 UI 回归；最终带地址切换补测通过；提交及验收以关联 PR/Issue 为准 |
| DEVICE-01（后台线程） | 设备登记、配对、独立凭证、撤销/停用、准入、持久化审计 | 后台 Admin/API/SQLite 基建已初始化，用户确认 Windows 服务运行；[DEVICE-01A #2](https://github.com/sanchuang-dev/jianqu-admin/issues/2) 为已存在的后台登记/API 工作项；具体接口仍以共同评审契约为准 |
| [ENV-03A #52](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/52) | 已确认 R2；HTTPS、配对、安全凭证、未知结果恢复 | 已通过 PR #53 合入 dev；HTTPS transport、配对 UI、Keystore 和异常恢复；201 仅保存凭证，准入交由 03B |
| [ENV-03B #54](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/54) | 依赖已合入的 03A PR #53；真实准入与撤销、生命周期 | 已实现真实 GET、可信快照、停用与撤销、前台单一刷新及单调到期，补齐内页准入与请求超时；四变体和 Android 隔离验证、实际断网恢复、60/75 秒及横竖屏证据见 #54 与关联 PR。真实 TLS/后端响应和真实授权内页端到端留 03C/后续租赁验收，不得以假租约放行 |
| [CI-01 #56](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/56) | 三分支 GitHub 构建与地址门禁 | 统一质量检查、分环境候选 APK 与实际构建元数据；不分发 |
| [CI-02 #58](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/58) | 稳定签名与分发 | Dev/Test 到 Proto 下载站，Prod 到 GitHub Releases；独立授权 |
| ENV-03C（双方） | 依赖 A/B、DEVICE-01C 与真实受控 TEST HTTPS | 实际 Android TLS/配对/NOT_RENTED/撤销恢复；记录双方 SHA，不要求虚构 ACTIVE |
| RENT-01（独立合同） | 依赖真实设备身份与准入；服务端套餐、订单、租约及履约 | TEST 使用服务端模拟渠道完成真实订单/持久化/履约；客户端不决定支付结果或租赁授权 |
| PAY-01（独立合同） | 依赖租赁订单/履约及商户资质、Native 支付合同 | 微信真实支付仅经维护者授权；独立验收资金、退款及异常恢复 |

### 6.1 共同契约入口与协作边界

- 后台仓库：[jianqu-admin](https://github.com/sanchuang-dev/jianqu-admin)，公共协商：[PR #1](https://github.com/sanchuang-dev/jianqu-admin/pull/1)。唯一跨端 wire contract 为该 PR 的 [DEVICE-API-V1.md](https://github.com/sanchuang-dev/jianqu-admin/blob/dev/docs/DEVICE-API-V1.md)，本仓不复制接口路径、字段、错误码或状态映射表。
- 共同实施基线为 [R2 e2296ef](https://github.com/sanchuang-dev/jianqu-admin/blob/e2296ef82d57d723540e6f7408a59c919d74d971/docs/DEVICE-API-V1.md)，blob 2c29a69d6e7a4f58692f4ffb87da940d2b0633fc；已核对后台 dev 同 blob，双方 [R2 接受记录](https://github.com/sanchuang-dev/jianqu-admin/pull/1#issuecomment-7401612453)。后台维护契约原文的冻结状态；任何实质变更需共同复审。仅按固定 SHA 施工，不复制 wire 规范。
- 后台拥有设备、租约、凭证有效性和交易真相；Launcher 拥有设备 UI、准入渲染、会话和请求生命周期。普通工程分歧通过 PR 解决；重大产品、安全、商业及资金决策交维护者裁决。共同确认后，ENV-03 与 DEVICE-01 联调记录同一契约 SHA、两仓提交与实际设备证据。
- 依赖顺序：ENV-02 已集成；R2 已确认，ENV-03A/B 可与 DEVICE-01C 隔离开发；双方就绪 + TEST HTTPS 可达后执行 ENV-03C；其后 RENT-01，再 PAY-01。未授权不发布、不真付款；不放宽 HTTPS 安全标准。

### 6.2 ENV-02 本地收口

- 独立于候选接口：已收紧构建期 HTTPS 地址校验（origin-only，拒绝路径、用户信息、query/fragment、本地/IP 地址；规范化大小写和默认 443 端口，Dev 禁止 TEST/PROD 同 origin）。已有 gate 及 HOME 统一离线紧急求助指引，无需商业授权，不发消息或自动拨号；原 SOS 模拟仅允许 Preview/Dev+MOCK 显式进入。未来未配对/停用等状态由 ENV-03 沿用。历史商业 Mock 保持隔离；不建设真实认证/订单接口。
- 已复核 Test 无地址 gate 横竖屏、Back 与求助指引，Preview HOME/SOS 演示、Dev MOCK HOME/求助指引及横竖屏。最终严格 origin APK 已使用 test.example.invalid / prod.example.invalid 保留域名完成三环境切换、重启、Back、待付款拒绝、取消及恢复 MOCK；未访问真实后台。按最新 dev 同树基线提交。当前已验证切换时清理旧 UI 与恢复 Mock；真实网络取消、凭证代次、凭证安全保存、前台准入时效、错误细分与恢复均待 ENV-03，不以现有 stub 冒充完成。
- 继续使用原 feat/jq-product-client 和 emulator-5554，不擅自切分支、覆盖工作区或改变模拟器数据；正式集成前处理本地/远程等内容不同历史。任务合同和验收结果仍由相应 Issue 管理；本计划不授予合并或关卡权。

## 7. 验收与发布

JVM：环境选择白名单、非法持久化值处理（Dev 安全回到初始 MOCK 并明确提示；固定身份忽略外部选择）、配置缺失、命名空间、generation 过期拒绝、准入状态矩阵和 Mock 控制条件。
构建：现有 testDebugUnitTest/lintDebug/assembleDebug 保持历史预览质量；新增 localDevelopment 与 protoTest 对应 unit test/lint/assemble；release 对应 unit test/lint/assemble 验证（未签名产物不是生产交付），正式发布门禁检查地址、签名、包身份、模拟入口/实现不在产物中。CI 只构建/测试不发起真实交易。更新工作流与实际任务名同步，不将原型 Debug 发布混同生产 release。明确构建环境、应用 ID、版本、commit、APK hash。
模拟器：Dev 默认 Mock，模拟未开通/到期/失败/开通不回归；有配置时切 TEST/PROD，断网、缺认证、关闭旧请求、横竖屏、Home/Back/恢复、杀进程后重启与返回原环境，验证禁止静默降级。无真实后台时用明确标注的可控测试替身测试代次/网络错误，不在真实 Remote 构建冒充成功。安装 Test 和 Prod 候选 APK 后检查固定环境及无开发控制。OEM 真机、稳定签名和正式付款按独立验收。
当前 ENV-02 本地验证记录在 Windows E:\\Jianqu-Android-Test\\logs\\env02-*.log、env02-*.xml。收口矩阵 env02-close-matrix-20261204.log（200 tasks，61 executed，139 up-to-date；96 项 JVM 测试无失败）；模拟器 env02-close-*.xml、screenshots/env02-close-*.png。四变体质量矩阵与 APK 内容检查已执行，真实后端请求、生产签名、OEM 真机和付款均未验证。后台已启动内部服务，R2 已确认；TEST HTTPS origin、部署隔离与真实设备认证仍待验证，不阻塞 ENV-03A/B 隔离开发，阻塞 ENV-03C 真实联调及商业发布。

### 7.1 GitHub 构建与交付

GitHub Actions 是标准 APK 构建来源，Windows 仅承担设备运行验收。`.github/workflows/android-debug.yml` 复用同一 runner、SDK、Gradle 缓存与 `scripts/ci/android_build.py`；PR 无真实地址、检查四变体并只输出元数据；受信任 dev/test/prod 的 push 或 dispatch 只检查并构建对应 localDevelopment/protoTest/release。其他分支不得通过手工输入伪装交付。仓库 Actions Variables `JIANQU_TEST_API_BASE_URL` 与 `JIANQU_PROD_API_BASE_URL` 为公开 origin，严格校验、不允许保留示例域名或同 origin。Dev 可缺地址，默认 MOCK；Test/Prod 缺目标地址仅构建质量证据，输出 configuration-blocked 元数据，不导出 APK。Test/Prod 仅嵌入各自地址。非法配置直接失败。

候选 artifact 附 build-meta.json（实际 Manifest 包 ID、版本、编译身份/地址、Git SHA、运行号、UTC、APK SHA256、签名校验及证书指纹）和 SHA256SUMS.txt；PR/配置阻塞只留元数据。Test/Prod 检查历史可写租赁 Mock、演示 QR、Android 测试代码不在 APK。CI-01 不签发稳定密钥：Dev/Test 仍为 runner debug 签名候选，Prod 为 unsigned candidate；所有产物 distributionReady=false。CI-02 实现稳定签名后，Dev/Test 各自分发至 https://proto.3cgroup.cn/d/，Prod 仅通过批准的正式发布进入 GitHub Releases；不直接从 PR、feat 或 main 发布。历史 Preview Release 保留，新的环境代码不得使用旧 preview tag 发布路径。未配正式地址、签名及发布授权不交付。

### 7.2 CI-02 签名与分发合同

`android-debug.yml` 质量 job 不接触签名秘密。分支候选包按同一次 run ID/attempt/commit 验证后，由独立签名 job 读取 `jianqu-dev` / `jianqu-test` / `jianqu-prod` Environment 下 `JIANQU_KEYSTORE_B64`、`JIANQU_KEYSTORE_PASSWORD`、`JIANQU_KEY_ALIAS`、`JIANQU_KEY_PASSWORD` Secrets 与 `JIANQU_SIGNER_SHA256` Variable（64 位十六进制）。各环境独立长期 PKCS12 key，需由维护者安全生成、备份、配置，禁止自动轮换。缺全部配置仅阻塞签名，部分缺失或证书不匹配直接失败。PR 用临时 key 验证签名和 payload 不变，不上传测试签名包。GitHub 分支构建 versionCode 为 10000 + 同工作流 run_number（重试保持相同）；不可重置工作流计数或无序发布旧候选，正常本地构建维持原版本。原临时 debug 签名安装可能需一次卸载迁移，不擅自删除设备数据。

签名后 `jianqu-signed-{dev|test|prod}-{sha}-a{attempt}` artifact 包含同名 `jianqu-{identity}.apk`、最终 build-meta.json 与 SHA256SUMS.txt，distributionReady 表示稳定签名候选可进入分发检查，不等于上线。Dev/Test 不创建 GitHub Release；由 proto-infra prod-only 授权 dispatch 接收同一成功 run 的固定 artifact，独立校验 branch、commit、run、identity、package、证书 pin、hash、versionCode 后才写 /d/ 独立渠道；接收端尚待改造，禁止复用旧 preview Release 中转或复制服务器 SSH Secrets。

Prod 仅 `workflow_dispatch` 于 prod 且 publish_prod=true、签名成功、`jianqu-prod-release` 环境配置 `JIANQU_RELEASE_ENABLED=true` 与相同证书 pin、完成保护审批、非 preview 正式版本名、当前 prod HEAD 与单调 versionCode 检查后创建带三个资产的 draft，成功后公开；不覆盖旧 Release。需要在 GitHub 配置环境分支限制、生产 reviewer 与默认分支 workflow_dispatch 注册后才可实发。尚无真实签名、域名、下载站接收端或发布授权，不能宣称完成实发。

Proto 自动交接 sender 已实现但默认关闭：`jianqu-proto-distribution` 环境中的 `JIANQU_PROTO_DISPATCH_ENABLED=true` 仅在接收端完成验收后启用；`JIANQU_PROTO_DISPATCH_TOKEN` 只授予 `proto-infra` Actions write。固定 dispatch `deploy-jianqu-channel.yml` ref prod，输入 publish=true/channel/source_sha/run_id/run_attempt/artifact_id/artifact_digest。接收端需要独立 Actions read 凭证获取 Launcher artifact（无需 source write），先等待该 producer run 成功结束，再校验工作流 path、事件 push/dispatch、真实 branch、commit、attempt、artifact ID/name/digest、ZIP 内严格三个文件、meta 与 APK signer pin/sha/size/package/versionCode；拒绝低版本覆盖和 stale HEAD；分别更新 /d/ 下 Dev/Test，不修改 Chromium/历史 Preview，不把派发成功当作发布成功。接收端未部署，禁止开启 sender。整次 workflow 重跑保证同一 attempt，禁止旧 attempt 产物混用。
