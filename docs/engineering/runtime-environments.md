# Launcher 构建身份与业务运行环境设计

2026-12-02｜产品方向已确认；工程设计方案（待独立 Issue 实施与验收）。当前工作线 feat/jq-product-client，设计核对基线 969488e。本文是环境设计的单一入口，落地后更新 device-admission.md、development.md 与构建命令，避免重复规则。相关合同 [JQ-015](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/46)、[JQ-016](https://github.com/sanchuang-dev/jianqu-senior-agent/issues/47) 为现有原型边界；[支付预研](../product/wechat-native-payment-research.md) 为后续接口参考，不是支付实施授权。

## 1. 已确认矩阵

| 构建身份 | 初始业务环境 | 可选环境 | 应用 ID | 可写本地 Mock |
| --- | --- | --- | --- | --- |
| Dev | MOCK | MOCK / TEST / PROD | cn.sanchuang.jianqu.development | 仅 MOCK |
| Test | TEST (Proto) | 固定 | cn.sanchuang.jianqu.test | 无 |
| Prod | PROD | 固定 | cn.sanchuang.jianqu | 无 |

Dev 首次启动默认 MOCK，保存最后一次合法选择；Test 与 Prod 不读取 Dev 的运行环境设置，不提供切换入口。TEST 后台默认服务端模拟支付，真实订单、持久化和履约；PROD 后台执行真实微信支付及正常鉴权。Dev 连接 PROD 时允许正常商业流程，不具有额外授权；真实资金联调另行授权。天气及 Android 系统能力不受公司业务环境选择影响。

源代码分支仍遵循组织 feat/* -> dev -> test -> prod；客户端构建身份与当前连接的后台环境不等于代码分支。生产后台发布只允许既定生产发布流程。Dev APK 是内部研发包，不用于交付客户。

## 2. 现状与最小改造

app/build.gradle.kts 已有 localDevelopment（继承 debug，.development），debug/release 映射 src/preview/java；公开 Debug 原型使用正式基础 applicationId。LauncherActivity 的 lazy access 固定为 DeviceAccessEnvironment.open(this)，admit() 同步调用 refresh()，HOME、Back、resume、设置和内部路由共用。DeviceAccessSource 混有开发 UI 扩展；LeaseCheckout 为同步 Mock 状态接口；LeaseGateView 包含硬编码模拟文案与示例价格。旧 DemoActivity 在 main 中仍含模拟付款按钮和 DemoRentalPrefs；不能只隔离新 admission Mock 就声称 Prod 无模拟付款能力。当前没有公司业务网络客户端或后台域名配置。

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

## 6. 工程切片（候选合同，未建卡）

| 工程包 | 目标 | 最小验收 |
| --- | --- | --- |
| ENV-01 构建及运行环境底座 | 保留 localDevelopment，新增 protoTest，定义 release 的固定 PROD，单一地址配置及环境白名单；保留隔离的历史 debug 预览 | 三种构建身份独立；首次 Dev 默认 MOCK、固定环境不能切换；缺 URL 有明确错误；不破坏既有预览发布 |
| ENV-02 Dev 切换与准入衔接 | 应用级会话、环境选择、取消/代次检查、隔离存储、已有 Mock 接入、异步状态入口与历史模拟入口隔离 | 模拟器可从 HOME/gate 切换，重启恢复选择、切回 Mock 恢复 Mock；远程未配置/未实现不授权，旧回调不能改变新环境；Test/Prod 无可写 Mock 入口/实现 |
| ENV-03 后台契约与 Remote 接入 | 后台可用后按独立身份认证/租赁合同实现同一真实网络客户端，TEST/PROD 配置及可信准入、错误恢复 | Proto 实际注册/查询/租赁状态、环境隔离与服务端验证；生产权限和真实状态证据独立取得 |
| PAY 接入（另立合同） | 真实 Native 下单、查询、履约、退款及运行环境联调 | Proto 服务端模拟支付全链路、经授权的真实微信测试、支付与履约一致性 |

ENV-01/02 顺序实施，后台未就绪也可完成；不要为 ENV-03 预制空壳端点或声称已接通。ENV-03 与真实支付需具体后端接口合同后施工。仍使用现有 feat/jq-product-client 工作线，禁止自行切分支，不自动发版。

## 7. 验收与发布

JVM：环境选择白名单、非法持久化值处理（Dev 安全回到初始 MOCK 并明确提示；固定身份忽略外部选择）、配置缺失、命名空间、generation 过期拒绝、准入状态矩阵和 Mock 控制条件。
构建：现有 testDebugUnitTest/lintDebug/assembleDebug 保持历史预览质量；新增 localDevelopment 与 protoTest 对应 unit test/lint/assemble；release 对应 unit test/lint/assemble 验证（未签名产物不是生产交付），正式发布门禁检查地址、签名、包身份、模拟入口/实现不在产物中。CI 只构建/测试不发起真实交易。更新工作流与实际任务名同步，不将原型 Debug 发布混同生产 release。明确构建环境、应用 ID、版本、commit、APK hash。
模拟器：Dev 默认 Mock，模拟未开通/到期/失败/开通不回归；有配置时切 TEST/PROD，断网、缺认证、关闭旧请求、横竖屏、Home/Back/恢复、杀进程后重启与返回原环境，验证禁止静默降级。无真实后台时用明确标注的可控测试替身测试代次/网络错误，不在真实 Remote 构建冒充成功。安装 Test 和 Prod 候选 APK 后检查固定环境及无开发控制。OEM 真机、稳定签名和正式付款按独立验收。
当前设计未执行构建或支付测试。实际后台域名、API、设备认证和生产签名尚未确定；不阻塞 ENV-01/02 设计与施工，但阻塞真实联调/商业发布。
