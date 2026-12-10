# 中国大陆法定工作日日历

本仓库的 `CN_WORKDAY` 重复规则依赖离线的国务院节假日安排数据。数据、生成物和测试的关系如下：

- 唯一数据源：`shared/fixtures/cn-work-calendar.json`
- 生成器与校验器：`scripts/cn-work-calendar.mjs`
- Android 生成物：`android/app/src/main/java/com/wootodo/domain/CnWorkCalendar.kt`
- macOS 生成物：`macos/Sources/WooTodoCore/CnWorkCalendar.swift`
- Rust 生成物：`shared/core-rust/src/cn_work_calendar.rs`

三个生成文件中的日期集合都来自同一份 fixture，禁止手工修改。`node scripts/cn-work-calendar.mjs check` 会重新生成并逐字节比较；不一致时 CI 和本地测试都应失败。

## 判定规则

1. 年份不在 fixture 的 `years` 中时返回 `null` / `nil` / `None`，绝不按周一至周五猜测。
2. `makeupWorkdays` 中的周末调休上班日优先判定为工作日。
3. `holidayRanges` 中的放假日期（含与假期连排的周末）判定为休息日。
4. 其余日期按普通周末规则判定：周一至周五上班，周六、周日休息。

`holidayRanges` 只记录国务院通知明确放假的连续区间，普通周末不逐日罗列；`makeupWorkdays` 逐条记录通知中的“上班”日期及其所属假期。

## 官方来源

fixture 中的每一年都记录国务院政策文件库链接、实际页面标题、HTTP 200 响应状态、核对日期，以及 `holiday-cn` 交叉校验地址。当前已核对的数据：

| 年份 | 国务院办公厅通知 | 发布日期 | 官方链接 |
| --- | --- | --- | --- |
| 2024 | 国务院办公厅关于2024年部分节假日安排的通知 | 2023-10-25 | <https://www.gov.cn/zhengce/zhengceku/202310/content_6911528.htm> |
| 2025 | 国务院办公厅关于2025年部分节假日安排的通知 | 2024-11-12 | <https://www.gov.cn/zhengce/zhengceku/202411/content_6986383.htm> |
| 2026 | 国务院办公厅关于2026年部分节假日安排的通知 | 2025-11-04 | <https://www.gov.cn/zhengce/zhengceku/202511/content_7047091.htm> |
| 2027 | 国务院办公厅关于2027年部分节假日安排的通知 | 2026-11-05 | <https://www.gov.cn/zhengce/zhengceku/202611/content_7085102.htm> |

2024 年数据用于保留既有年份支持；2025、2026、2027 年数据均逐条核对通知正文。2024 年除夕仅鼓励休息，未列入法定放假区间。`holiday-cn` 仅用于逐日交叉校验，官方通知才是最终依据。

联网复核：

```sh
node scripts/cn-work-calendar.mjs verify-sources
```

该命令会重新请求上表中的官方页面，检查 HTTP 状态、页面标题和年份，并从 `NateScarlet/holiday-cn` 拉取同一年数据，逐条比较日期、假期名称和是否放假。网络不可用或官方页面结构变化时，命令会明确失败，不会静默通过。

## 年度更新

每年国务院办公厅发布下一年度通知后再更新，不得根据日历推算或提前编造：

1. 打开官方通知，确认页面标题包含“关于`YYYY`年部分节假日安排的通知”，并记录 HTTP 200、发布日期和实际链接。
2. 在 `shared/fixtures/cn-work-calendar.json` 的 `years` 中新增该年份：
   - `source` 写入通知标题、链接、发布日期、`responseStatus: 200`、`verifiedAt` 和 `crossCheck`；
   - `holidayRanges` 按通知中的连续放假区间记录，区间要包含其中的周末；
   - `makeupWorkdays` 逐条记录通知中明确的周末上班日，`holiday` 写对应假期名称；
   - 将年份加入 `scripts/cn-work-calendar.mjs` 的 `requiredYears`，防止后续误删。
3. 运行联网复核：

   ```sh
   node scripts/cn-work-calendar.mjs verify-sources
   ```

4. 根据 fixture 重新生成三端文件：

   ```sh
   node scripts/cn-work-calendar.mjs generate
   ```

5. 校验生成物与 fixture 一致：

   ```sh
   node scripts/cn-work-calendar.mjs check
   ```

6. 运行对应平台测试：

   ```sh
   npm run test:core
   npm run test:macos
   npm run test:android
   ```

7. 随应用版本发布生成物；fixture 和生成物必须一起提交，不能只更新某一端。

新增年份只影响从该年份起的判定。跨年查询不得把上一年的调休或假期规则带入下一年；生成器和三端测试都覆盖了 12 月 31 日、1 月 1 日、春节前后以及未知年份边界。
