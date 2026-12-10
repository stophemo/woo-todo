# 跨端协议

`shared/` 不包含任何客户端运行时代码。Swift、Kotlin 与 TypeScript 各自实现协议，并共同消费这里的 Schema 和 golden vectors。

## 内容

- `schema/task.schema.json`：解密后的任务或 tombstone 正文。
- `schema/sync.schema.json`：`POST /v1/sync` 的裸 `data` 请求/响应结构。
- `schema/webdav-operation.schema.json`：第三方 WebDAV 中每个不可变密文操作对象的格式。
- `schema/webdav-setup-link.schema.json`：桌面端到 Android 的 WebDAV 配置深链参数；只在两台设备近旁传递，不经过同步服务。
- `schema/webdav-pairing.schema.json`：第三方 WebDAV `v1/pairing/` 下 offer、claim、join、resolve、approval 五类配对文件的严格结构；只含临时公钥、设备信息、vaultId 与 vaultKey 密文。
- `schema/webdav-device.schema.json`：第三方 WebDAV `v1/<vaultId>/devices/<deviceId>.json` 设备心跳信封；只含 format、protocolVersion、deviceId、nonce 与 ciphertext，其余设备元数据由客户端在密文内约定。
- `schema/backup.schema.json`：`.wootodo` 加密文件外层格式。
- `schema/backup-plaintext.schema.json`：备份解密后的任务、可选 tombstone 删除屏障与自建服务恢复凭据；不包含 WebDAV 凭据。
- `fixtures/period-cases.json`：`Asia/Shanghai` 跨日、周、月边界。
- `fixtures/task-payloads.json`：任务正文和历史状态样例。
- `fixtures/task-validation-cases.json`：Wire v1 时区、数值上限、周期起点、v2/v3 可选排期字段与重复规则的跨端正反例。
- `fixtures/sync-request.json`：增量同步请求样例。
- `fixtures/webdav-operation.json`：WebDAV 操作对象样例。
- `fixtures/webdav-setup-link.json`：WebDAV 配置深链的脱敏字段向量，不包含真实账号、应用密码或密钥。
- `fixtures/webdav-pairing-*.json`：Path A（offer→claim→approval）与 Path B（join→resolve→approval）的完整配对样例；Path A 的 approval 为 `webdav-pairing-approval-path-a.json`（无 `approverPublicKey`），Path B 的 approval 为 `webdav-pairing-approval.json`（带 `approverPublicKey`），公钥与密文均为测试占位值。
- `fixtures/webdav-device.json`：WebDAV 设备心跳信封样例，nonce 与 ciphertext 为符合长度的测试占位值。
- `fixtures/crypto-vectors.json`：确定性 ID、同步 AES-GCM、X25519/HKDF 配对向量。
- `fixtures/backup-vectors.json`：PBKDF2、备份 AAD 与 AES-GCM 跨端向量。
- `reference/`：只用于验证向量的 Node 零依赖参考测试。

## 兼容规则

- 所有时间戳均为 Unix epoch 毫秒。
- 周期起点使用 `YYYY-MM-DD`，周任务的日期必须是周一，月任务必须是每月 1 日。
- 二进制字段使用无填充 Base64URL。
- 新增必填字段或改变加密/AAD 属于破坏性协议变更，必须提升 `protocolVersion`。
- WebDAV 对象按 `v1/<vaultId>/ops/<opId 前两位>/<opId>.json` 寻址；对象只创建一次，重复上传必须写入相同字节。
- WebDAV 的 `vaultId`、`deviceId`、`opId` 与 `entityId` 必须以 ASCII 字母或数字开头，防止路径组件被解释为 `.` 或 `..`。
- WebDAV 配对文件位于 `v1/pairing/`，文件名分别为 `offer-<code>-<pairingId>.json`、`claim-<pairingId>.json`、`join-<code>-<pairingId>.json`、`resolve-<pairingId>.json`、`approval-<pairingId>.json`；五类文件字段严格匹配 `kind`，未知字段拒绝。
- 配对文件只含 32 字节 X25519 公钥、设备信息、`vaultId` 与 `vaultKeyEnvelope`；六位码只用于定位文件，六位核对码必须两端人工比对；TTL 为 5 分钟。
- `vaultKeyEnvelope.ciphertext` 为 32 字节 vaultKey 加 16 字节 AES-GCM 标签（48 字节），`nonce` 为 12 字节，均使用无填充 Base64URL。
- 备份口令先做 Unicode NFKC 规范化，再以 UTF-8 字节执行 PBKDF2-HMAC-SHA256。
- 服务端 HTTP 成功外层 `ok/data/requestId` 不在 `sync.schema.json` 中；客户端仍必须验证该 envelope。

## 任务排期 v2（可选字段）

新客户端写任务时使用以下可选字段；旧客户端不发送时保持旧语义，`protocolVersion` 仍为 `1`。

- `scheduleVersion`: `2`；缺失或 `null` 表示旧排期。
- `repeatEveryDays`: 重复任务的间隔天数，只能是 `1` 或 `7`，缺省为 `1`；一次性任务必须为 `1`。
- `alarmEnabled`: 是否启用精确闹钟，缺省 `false`；为 `true` 时必须同时有 `reminderTime`。Windows 只透传并保留该字段，通知仍按提醒时间触发；精确闹钟由 Android 实现。

规则：

- `scheduleVersion = 2` 仅用于 `timeType = day`，且必须有 `periodStart`，一次性与重复任务相同。
- 旧 `week`/`month`/`someday` 任务继续使用缺失或 `null` 的 `scheduleVersion`，不得升级为 2。
- `deadlineDate` 可空：一次性任务表示自身结束日，重复任务表示固定的系列截止日；两者为 `null` 时都表示无限持续，截止日含当天。
- v2 的 `day` 重复任务按 `repeatEveryDays` 推进；旧 `daily` 任务导入时保持旧 ID 和旧状态，首次结算只生成当前一期，不补造历史。
- 结算自动放弃的 `settledAt` 取 occurrence 窗口最后一天的上海 `00:00`；`updatedAt` 取该值与原有值的较大者，不回退。同日完成不补当前期。
- 旧 `daily` 任务的单日或无截止语义视为无限；旧长区间的 `end` 视为系列截止，不改写历史任务 ID。
- 删除或取消过的周期是屏障：结算不得恢复已删除实例，也不得跨过删除点继续生成。
- `reminderDate` 是重复系列的提醒相位。正偏移（晚于 `periodStart`）表示系列首次通知日；Android、macOS 与 Rust 共享核心按同一规则结算：保留尚未到来的首个通知日，它过去后再按 occurrence 间隔推进，保证通知对应当天真实未完成实例。负偏移保持原提前量，首期已过不补发。
- 旧 `once`、`someday` 任务可继续导入；不发送新字段时行为不变。

## 任务排期 v3（重复规则）

v3 沿用 v2 的 `day` 与 `periodStart`，增加结构化重复规则和提醒方式；`protocolVersion` 仍为 `1`。

- `scheduleVersion`: `3`；v3 仅用于 `timeType = day` 且必须有 `periodStart`。
- `repeatEveryDays`: v3 缺失或为 `1`；v3 的重复相位由 `repeatRule` 决定。
- `alarmEnabled`: v3 缺失或为 `false`；v3 不使用旧的闹钟开关。
- `repeatRule`: 重复规则字符串。仅 v3 可携带非空值；`recurrence = repeat` 时必填，`once` 时不得设置。
- `reminderMode`: `silent`、`sound`、`vibrate`、`both` 之一。仅 v3 可携带非空值，且必须同时提供非空 `reminderTime`。

`reminderMode` 表示提醒呈现方式：`silent` 静默、`sound` 声音、`vibrate` 振动、`both` 声音与振动；平台能力不足时降级为可用方式，但仍保留原值。

`repeatRule` 与 `reminderMode` 为可选字段；缺失与显式 `null` 等价。Kotlin 与 Swift 解码均把 `null` 视为未设置，编码端省略 `null`。非 v3 任务的这两个字段必须缺失或为 `null`。

### 重复规则语法

`n` 一律为 `1..99` 的十进制整数，无前导零。所有规则以 `periodStart` 为首期相位锚点，首次发生不早于 `max(periodStart, 当前日期)`。

- `CN_WORKDAY`：中国大陆实际工作日。数据源为 `shared/fixtures/cn-work-calendar.json`，周末调休上班日计为工作日，法定放假区间（含其中的周末）计为休息日；未收录年份不得按周一至周五猜测，客户端保留系列并等待日历数据更新。
- `D:n`：每 `n` 天一次。
- `W:n:digits`：每 `n` 周于指定 ISO 星期发生。`1` 为周一、`7` 为周日；`digits` 必须是严格升序且不重复的 `1..7`，例如 `W:2:135` 表示每两周的周一、周三、周五。
- `M:n:(1..31|L)`：每 `n` 个月的第 `1..31` 日或月末（`L`）。日期超出当月天数时夹紧到当月最后一天，但规则本身不改写：`M:1:31` 在二月落在 28/29 日，三月仍按 31 日计算。
- `Y:n:MM-DD`：每 `n` 年的指定月日。`MM`、`DD` 均为两位；`02-29` 有效，平年夹紧到 `02-28`，下一次闰年仍回到 `02-29`。

`repeatRule` 只允许上述规范形式，不允许前后空白或大小写变体。`W:n` 以 `periodStart` 所在 ISO 周为第 0 周，`M:n` 与 `Y:n` 分别以 `periodStart` 所在月、年为锚点；月末夹紧与闰日夹紧只影响单次发生日期，不改变后续相位。

## 本地校验

```bash
npm run validate:contracts
npm run test:crypto
```
