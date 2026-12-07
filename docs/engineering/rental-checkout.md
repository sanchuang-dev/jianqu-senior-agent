# RENT-01 Launcher 租赁接入

日期：2026-12-05｜RENT-01 真实 TEST 10153 跨端租赁纵切已验收；PAY-01 Native 收银为本轮待验证候选。
服务端唯一契约：[jianqu-admin/docs/RENT-01.md](https://github.com/sanchuang-dev/jianqu-admin/blob/dev/docs/RENT-01.md)。

## 边界

- 价格、套餐上下架、订单、支付事实与租约均由服务端决定。Launcher 不提交金额，不写入租约，不把“我已付款”当授权。
- `LeaseCheckout` 只负责展示和请求；`DeviceAccessSource`/`RemoteDeviceAccess` 仍只由可信 `GET /api/device/v1/admission` 授予 HOME。
- RENT-01 只有 `simulated_test` 渠道。UI 明确显示“TEST 模拟支付 · 不产生真实扣款”，白色区域写明无二维码、不会扣款；不绘制可扫描图案。
- PAY-01：只接受可信设备 HTTPS 响应中的 `wechat_native` / `simulated:false` / `providerState:payable` / 未支付开放订单及符合微信 Native scheme 的 `codeUrl`。白底黑码由固定 ZXing Core 3.5.4 纯编码器生成，无扫码 SDK、外部联网或支付密钥；服务端未返回码、过期、请求失败、后台切换或付款确认时隐藏二维码。模拟渠道仍禁止二维码。
- 支付中/确认中提示“请勿重复付款”；`paid + failed` 显示“已收款但开通异常”，隐藏付款动作，只提供联系运营。
- Mock 仅在 `localDevelopment` source set；`debug` 仍是历史 PREVIEW；`protoTest/release` 缺少配置时 fail-closed，不回退 MOCK。

## wire 行为

| 事件 | Launcher 行为 |
| --- | --- |
| 进入 NOT_RENTED/EXPIRED | 读取已上架套餐；失败显示原因与重试 |
| 选择套餐并开通/续租 | 持久化幂等键后 `POST rental-orders`；超时/断网保留同一键，重试复用 |
| 创建成功 | 展示服务端金额、租期、设备、支付期限；每 3 秒查询订单 |
| TEST 模拟确认 | 用户按钮只请求服务端模拟渠道结算该意图；随后统一刷新订单与准入 |
| 已履约 | 自动触发 `requestRefresh`，重新准入后才进入 HOME |
| 已收款但履约失败 | 不显示付款按钮，提示联系运营 |
| 订单取消/关闭/超时 | 允许重新选择套餐与创建新订单 |
| 限流 | 尊重 `Retry-After`，不自动重放写请求 |

## 代码

- `admission/LeaseCheckout.kt`：展示模型、阶段、接口。
- `admission/RemoteCheckout.kt`：主线程远程订单/支付轮询、幂等键、限流。
- `device/RentalWire.kt`：严格 JSON/环境/金额/设备归属校验，拒绝模拟渠道二维码。
- `device/DeviceHttpsClient.kt`：固定设备路由、无 Cookie/重定向/重试、15s 总期限。
- `admission/LeaseGateView.kt`：套餐、收银、支付状态、横竖屏、紧急求助保留。

## 验证与缺口

- JVM：`RentalWireTest`、`LeaseCheckoutTest`；仓库标准 `testDebugUnitTest/lintDebug/assembleDebug` 与 localDevelopment 对应任务。
- 模拟器：租赁选择、Mock 收银、模拟确认、到期续租恢复、横竖屏；证据见交付报告。
- RENT-01 真实 TEST 验收见 [后台工程卡](https://github.com/sanchuang-dev/jianqu-admin/pull/20) 与 [实测记录](https://github.com/sanchuang-dev/jianqu-admin/pull/1#issuecomment-7434222273)。PAY-01 新增 wire 负例与二维码编码/解码回归；待 CI、目标模拟器及真实资金授权后联调。后端 Native 运行入口、商业租期策略及实际商户尚未完成；不得宣称微信真实收款可用。
