#!/usr/bin/env node
// 中国大陆法定工作日数据生成与校验。
//
// 用法：
//   node scripts/cn-work-calendar.mjs check
//   node scripts/cn-work-calendar.mjs generate
//   node scripts/cn-work-calendar.mjs verify-sources
//
// 数据只来自 shared/fixtures/cn-work-calendar.json；三端实现均由本脚本生成，
// 不要在生成文件里手改数据。

import { readFile, writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import path from "node:path";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const fixtureRelativePath = "shared/fixtures/cn-work-calendar.json";
const fixturePath = path.join(root, fixtureRelativePath);

const generatedFiles = {
  kotlin: {
    relativePath: "android/app/src/main/java/com/wootodo/domain/CnWorkCalendar.kt",
    render: renderKotlin,
  },
  swift: {
    relativePath: "macos/Sources/WooTodoCore/CnWorkCalendar.swift",
    render: renderSwift,
  },
  rust: {
    relativePath: "shared/core-rust/src/cn_work_calendar.rs",
    render: renderRust,
  },
};

// 已由官方通知确认、必须在 fixture 中保留的年份；新增年度时同步追加。
const requiredYears = [2024, 2025, 2026, 2027];
const isoDatePattern = /^(\d{4})-(\d{2})-(\d{2})$/;
const chinaTimezone = "Asia/Shanghai";

function fail(message) {
  throw new Error(message);
}

function parseIsoDate(value, label) {
  if (typeof value !== "string") {
    fail(`${label} 必须是 YYYY-MM-DD 字符串`);
  }
  const match = isoDatePattern.exec(value);
  if (!match) {
    fail(`${label} 不是合法的 YYYY-MM-DD：${value}`);
  }
  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  const date = new Date(Date.UTC(year, month - 1, day));
  if (
    date.getUTCFullYear() !== year ||
    date.getUTCMonth() !== month - 1 ||
    date.getUTCDate() !== day
  ) {
    fail(`${label} 不是真实存在的日期：${value}`);
  }
  return { year, month, day, date, iso: value };
}

function addDays(isoDate, days) {
  const parsed = parseIsoDate(isoDate, "日期");
  parsed.date.setUTCDate(parsed.date.getUTCDate() + days);
  return parsed.date.toISOString().slice(0, 10);
}

function isoParts(isoDate, label = "日期") {
  const { year, month, day } = parseIsoDate(isoDate, label);
  return { year, month, day };
}

function isWeekend(isoDate) {
  const day = parseIsoDate(isoDate, "日期").date.getUTCDay();
  return day === 0 || day === 6;
}

function validateSource(source, year) {
  if (!source || typeof source !== "object" || Array.isArray(source)) {
    fail(`${year} 年缺少 source 对象`);
  }
  if (source.publisher !== "国务院办公厅") {
    fail(`${year} 年 source.publisher 必须是国务院办公厅`);
  }
  const expectedTitlePart = `关于${year}年部分节假日安排的通知`;
  if (
    typeof source.title !== "string" ||
    !source.title.includes(expectedTitlePart)
  ) {
    fail(`${year} 年 source.title 未记录官方通知标题`);
  }
  if (
    typeof source.url !== "string" ||
    !/^https:\/\/www\.gov\.cn\/zhengce\/zhengceku\/\d{6}\/content_\d+\.htm$/u.test(
      source.url,
    )
  ) {
    fail(`${year} 年 source.url 必须是国务院政策文件库 HTTPS 链接`);
  }
  parseIsoDate(source.publishedDate, `${year} 年 source.publishedDate`);
  parseIsoDate(source.verifiedAt, `${year} 年 source.verifiedAt`);
  if (source.responseStatus !== 200) {
    fail(`${year} 年 source.responseStatus 必须记录为 200`);
  }
  if (
    typeof source.crossCheck !== "string" ||
    !/^https:\/\/github\.com\/NateScarlet\/holiday-cn\/blob\/[^/]+\/\d{4}\.json$/u.test(
      source.crossCheck,
    ) ||
    !source.crossCheck.endsWith(`/${year}.json`)
  ) {
    fail(
      `${year} 年 source.crossCheck 必须指向 NateScarlet/holiday-cn 的 ${year}.json`,
    );
  }
}

function loadAndValidateFixture(fixture) {
  if (fixture.schemaVersion !== 1) {
    fail("fixture.schemaVersion 必须为 1");
  }
  if (fixture.timezone !== chinaTimezone) {
    fail(`fixture.timezone 必须为 ${chinaTimezone}`);
  }
  if (!Array.isArray(fixture.years) || fixture.years.length === 0) {
    fail("fixture.years 必须是非空数组");
  }

  const years = new Map();
  for (const entry of fixture.years) {
    if (!entry || typeof entry !== "object" || Array.isArray(entry)) {
      fail("fixture.years 中存在非法条目");
    }
    if (!Number.isInteger(entry.year) || entry.year < 2000 || entry.year > 2100) {
      fail(`年份不合法：${entry.year}`);
    }
    if (years.has(entry.year)) {
      fail(`年份重复：${entry.year}`);
    }
    validateSource(entry.source, entry.year);

    if (!Array.isArray(entry.holidayRanges) || entry.holidayRanges.length === 0) {
      fail(`${entry.year} 年 holidayRanges 不能为空`);
    }
    if (!Array.isArray(entry.makeupWorkdays)) {
      fail(`${entry.year} 年 makeupWorkdays 必须是数组`);
    }

    const holidays = new Map();
    for (const [index, range] of entry.holidayRanges.entries()) {
      const label = `${entry.year} 年 holidayRanges[${index}]`;
      if (typeof range.name !== "string" || range.name.trim() === "") {
        fail(`${label} 缺少假期名称`);
      }
      const start = parseIsoDate(range.start, `${label}.start`);
      const end = parseIsoDate(range.end, `${label}.end`);
      if (start.year !== entry.year || end.year !== entry.year) {
        fail(`${label} 必须完全落在 ${entry.year} 年`);
      }
      if (start.date > end.date) {
        fail(`${label} 的 start 晚于 end`);
      }
      for (let cursor = range.start; cursor <= range.end; cursor = addDays(cursor, 1)) {
        if (holidays.has(cursor)) {
          fail(`${entry.year} 年假期日期重叠：${cursor}`);
        }
        holidays.set(cursor, range.name);
      }
    }

    const makeupWorkdays = new Map();
    for (const [index, item] of entry.makeupWorkdays.entries()) {
      const label = `${entry.year} 年 makeupWorkdays[${index}]`;
      const parsed = parseIsoDate(item.date, `${label}.date`);
      if (parsed.year !== entry.year) {
        fail(`${label} 必须落在 ${entry.year} 年`);
      }
      if (typeof item.holiday !== "string" || item.holiday.trim() === "") {
        fail(`${label} 缺少对应假期名称`);
      }
      if (makeupWorkdays.has(item.date)) {
        fail(`${entry.year} 年调休上班日重复：${item.date}`);
      }
      if (holidays.has(item.date)) {
        fail(`${entry.year} 年调休上班日与放假区间冲突：${item.date}`);
      }
      if (!isWeekend(item.date)) {
        fail(`${label} 必须是周末：${item.date}`);
      }
      if (![...holidays.values()].includes(item.holiday)) {
        fail(`${label} 对应的假期名称不在 holidayRanges 中：${item.holiday}`);
      }
      makeupWorkdays.set(item.date, item.holiday);
    }

    years.set(entry.year, {
      ...entry,
      holidays,
      makeupWorkdays,
    });
  }

  for (const year of requiredYears) {
    if (!years.has(year)) {
      fail(`fixture 缺少 ${year} 年官方工作日数据`);
    }
  }

  return [...years.values()].sort((a, b) => a.year - b.year);
}

function expandHolidayDays(entry) {
  return [...entry.holidays.entries()]
    .map(([date, name]) => ({ date, name, isOffDay: true }))
    .sort((a, b) => a.date.localeCompare(b.date));
}

function expandMakeupDays(entry) {
  return [...entry.makeupWorkdays.entries()]
    .map(([date, holiday]) => ({
      date,
      name: holiday,
      isOffDay: false,
    }))
    .sort((a, b) => a.date.localeCompare(b.date));
}

function expandAllDays(entry) {
  return [...expandHolidayDays(entry), ...expandMakeupDays(entry)].sort((a, b) =>
    a.date.localeCompare(b.date),
  );
}

function generatedHeader(commentPrefix = "//") {
  return [
    `${commentPrefix} 该文件由 scripts/cn-work-calendar.mjs 根据`,
    `${commentPrefix} ${fixtureRelativePath} 自动生成，请勿手工修改。`,
    `${commentPrefix} 更新数据后运行：node scripts/cn-work-calendar.mjs generate`,
  ].join("\n");
}

function renderKotlin(entries) {
  const years = entries.map((entry) => entry.year).join(", ");
  const holidayDates = entries.flatMap((entry) => [
    ...entry.holidays.keys(),
  ]);
  const makeupDates = entries.flatMap((entry) => [
    ...entry.makeupWorkdays.keys(),
  ]);
  const holidayLines = holidayDates
    .sort()
    .map((date) => {
      const { year, month, day } = isoParts(date);
      return `        LocalDate.of(${year}, ${month}, ${day}),`;
    })
    .join("\n");
  const makeupLines = makeupDates
    .sort()
    .map((date) => {
      const { year, month, day } = isoParts(date);
      return `        LocalDate.of(${year}, ${month}, ${day}),`;
    })
    .join("\n");

  return `${generatedHeader()}
package com.wootodo.domain

import java.time.LocalDate

/**
 * 中国大陆法定工作日日历。
 *
 * 数据来自国务院办公厅节假日安排通知，覆盖 fixture 中列出的年份。
 * 周末调休上班日优先于放假区间；普通周末休息。未收录年份返回 null，
 * 调用方不得按周一至周五猜测。
 */
object CnWorkCalendar {
    private val knownYears = setOf(${years})

    /** 国务院通知中的放假区间（含区间内的周末）。 */
    private val holidays: Set<LocalDate> = setOf(
${holidayLines}
    )

    /** 国务院通知中明确的周末调休上班日。 */
    private val makeupWorkdays: Set<LocalDate> = setOf(
${makeupLines}
    )

    fun isWorkday(date: LocalDate): Boolean? {
        if (date.year !in knownYears) return null
        if (date in makeupWorkdays) return true
        if (date in holidays) return false
        return date.dayOfWeek.value <= 5
    }
}
`;
}

function renderSwift(entries) {
  const years = entries.map((entry) => entry.year).join(", ");
  const holidayDates = entries
    .flatMap((entry) => [...entry.holidays.keys()])
    .sort()
    .map((date) => `        "${date}",`)
    .join("\n");
  const makeupDates = entries
    .flatMap((entry) => [...entry.makeupWorkdays.keys()])
    .sort()
    .map((date) => `        "${date}",`)
    .join("\n");

  return `${generatedHeader()}
import Foundation

/// 中国大陆法定工作日日历。
///
/// 数据来自国务院办公厅节假日安排通知，覆盖 fixture 中列出的年份。
/// 周末调休上班日优先于放假区间；普通周末休息。未收录年份返回 nil，
/// 调用方不得按周一至周五猜测。
public enum CnWorkCalendar {
    private static let knownYears: Set<Int> = [${years}]

    /// 国务院通知中的放假区间（含区间内的周末）。
    private static let holidays: Set<String> = [
${holidayDates}
    ]

    /// 国务院通知中明确的周末调休上班日。
    private static let makeupWorkdays: Set<String> = [
${makeupDates}
    ]

    public static func isWorkday(_ isoDate: String) -> Bool? {
        let parts = isoDate.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3,
              parts[0].count == 4,
              parts[1].count == 2,
              parts[2].count == 2,
              let year = Int(parts[0]),
              let month = Int(parts[1]),
              let day = Int(parts[2]),
              knownYears.contains(year) else {
            return nil
        }

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        guard let date = calendar.date(from: DateComponents(year: year, month: month, day: day)),
              calendar.component(.year, from: date) == year,
              calendar.component(.month, from: date) == month,
              calendar.component(.day, from: date) == day else {
            return nil
        }

        if makeupWorkdays.contains(isoDate) { return true }
        if holidays.contains(isoDate) { return false }
        let weekday = calendar.component(.weekday, from: date)
        return weekday != 1 && weekday != 7
    }
}
`;
}

function renderRust(entries) {
  const years = entries.map((entry) => entry.year).join(", ");
  const holidayTuples = entries
    .flatMap((entry) => [...entry.holidays.keys()])
    .sort()
    .map((date) => {
      const { year, month, day } = isoParts(date);
      return `    (${year}, ${month}, ${day}),`;
    })
    .join("\n");
  const makeupTuples = entries
    .flatMap((entry) => [...entry.makeupWorkdays.keys()])
    .sort()
    .map((date) => {
      const { year, month, day } = isoParts(date);
      return `    (${year}, ${month}, ${day}),`;
    })
    .join("\n");

  return `${generatedHeader()}
use chrono::{Datelike, NaiveDate, Weekday};

const KNOWN_YEARS: &[i32] = &[${years}];

/// 国务院通知中的放假区间（含区间内的周末）。
const HOLIDAYS: &[(i32, u32, u32)] = &[
${holidayTuples}
];

/// 国务院通知中明确的周末调休上班日。
const MAKEUP_WORKDAYS: &[(i32, u32, u32)] = &[
${makeupTuples}
];

/// 查询中国大陆法定工作日。
///
/// 周末调休上班日优先于放假区间；普通周末休息。未收录年份返回 None，
/// 调用方不得按周一至周五猜测。
#[allow(dead_code)] // 等待 CN_WORKDAY 规则接入共享核心。
pub(crate) fn is_workday(date: NaiveDate) -> Option<bool> {
    if !KNOWN_YEARS.contains(&date.year()) {
        return None;
    }

    let key = (date.year(), date.month(), date.day());
    if MAKEUP_WORKDAYS.contains(&key) {
        return Some(true);
    }
    if HOLIDAYS.contains(&key) {
        return Some(false);
    }
    Some(!matches!(date.weekday(), Weekday::Sat | Weekday::Sun))
}
`;
}

async function readFixture() {
  const source = await readFile(fixturePath, "utf8");
  let fixture;
  try {
    fixture = JSON.parse(source);
  } catch (error) {
    fail(`无法解析 ${fixtureRelativePath}：${error.message}`);
  }
  return loadAndValidateFixture(fixture);
}

function renderGeneratedFiles(entries) {
  return Object.entries(generatedFiles).map(([name, target]) => ({
    name,
    relativePath: target.relativePath,
    content: target.render(entries),
  }));
}

async function generate() {
  const entries = await readFixture();
  const files = renderGeneratedFiles(entries);
  for (const file of files) {
    await writeFile(path.join(root, file.relativePath), file.content, "utf8");
    console.log(`已生成 ${file.relativePath}`);
  }
  console.log(`数据更新完成，共 ${entries.length} 个年份。`);
}

async function check() {
  const entries = await readFixture();
  const files = renderGeneratedFiles(entries);
  const mismatches = [];

  for (const file of files) {
    let actual = "";
    try {
      actual = await readFile(path.join(root, file.relativePath), "utf8");
    } catch (error) {
      if (error.code === "ENOENT") {
        mismatches.push(`${file.relativePath} 不存在`);
        continue;
      }
      throw error;
    }
    if (actual !== file.content) {
      mismatches.push(`${file.relativePath} 与 fixture 生成结果不一致`);
    }
  }

  if (mismatches.length > 0) {
    fail(
      [
        "工作日历生成物校验失败：",
        ...mismatches.map((item) => `- ${item}`),
        "请运行 node scripts/cn-work-calendar.mjs generate 后重新检查。",
      ].join("\n"),
    );
  }

  const yearList = entries.map((entry) => entry.year).join("、");
  console.log(`工作日历校验通过：${yearList} 年数据与三端生成物一致。`);
}

function decodeHtmlEntities(value) {
  return value
    .replace(/&#x([0-9a-f]+);/giu, (_, hex) => String.fromCodePoint(Number.parseInt(hex, 16)))
    .replace(/&#(\d+);/gu, (_, decimal) => String.fromCodePoint(Number(decimal)))
    .replace(/&nbsp;/gu, " ")
    .replace(/&amp;/gu, "&")
    .replace(/&lt;/gu, "<")
    .replace(/&gt;/gu, ">")
    .replace(/&quot;/gu, "\"")
    .replace(/&#39;/gu, "'");
}

async function fetchChecked(url, options = {}) {
  const response = await fetch(url, {
    ...options,
    signal: AbortSignal.timeout(30_000),
  });
  if (!response.ok) {
    fail(`请求失败（HTTP ${response.status}）：${url}`);
  }
  return response;
}

async function verifyOfficialSource(entry) {
  const response = await fetchChecked(entry.source.url, {
    headers: {
      "User-Agent":
        "Mozilla/5.0 (compatible; woo-todo-calendar-verifier/1.0; +https://github.com/)",
    },
  });
  const html = await response.text();
  const titleMatch = /<title[^>]*>([\s\S]*?)<\/title>/iu.exec(html);
  if (!titleMatch) {
    fail(`${entry.year} 年官方通知页面缺少 title`);
  }
  const title = decodeHtmlEntities(titleMatch[1]).replace(/\s+/gu, " ").trim();
  if (!title.includes(entry.source.title)) {
    fail(
      `${entry.year} 年官方通知标题不符：\n期望包含：${entry.source.title}\n实际：${title}`,
    );
  }
  if (!title.includes(`${entry.year}年`)) {
    fail(`${entry.year} 年官方通知标题未包含年份：${title}`);
  }
  return title;
}

async function verifyHolidayCn(entry) {
  const apiUrl =
    `https://api.github.com/repos/NateScarlet/holiday-cn/contents/` +
    `${entry.year}.json?ref=master`;
  const response = await fetchChecked(apiUrl, {
    headers: {
      Accept: "application/vnd.github.raw+json",
      "User-Agent": "woo-todo-calendar-verifier",
    },
  });
  const data = await response.json();
  if (data.year !== entry.year) {
    fail(`${entry.year} 年 holiday-cn 数据的 year 字段为 ${data.year}`);
  }
  if (!Array.isArray(data.papers) || !data.papers.includes(entry.source.url)) {
    fail(`${entry.year} 年 holiday-cn 未引用 fixture 中的官方通知链接`);
  }

  const expected = expandAllDays(entry);
  const actual = data.days
    .map((day) => ({
      date: day.date,
      name: day.name,
      isOffDay: day.isOffDay,
    }))
    .sort((a, b) => a.date.localeCompare(b.date));

  if (actual.length !== expected.length) {
    fail(
      `${entry.year} 年 holiday-cn 日期数量不符：期望 ${expected.length}，实际 ${actual.length}`,
    );
  }
  for (let index = 0; index < expected.length; index += 1) {
    const left = expected[index];
    const right = actual[index];
    if (
      left.date !== right.date ||
      left.name !== right.name ||
      left.isOffDay !== right.isOffDay
    ) {
      fail(
        `${entry.year} 年 holiday-cn 第 ${index + 1} 条记录不符：` +
          `期望 ${JSON.stringify(left)}，实际 ${JSON.stringify(right)}`,
      );
    }
  }
}

async function verifySources() {
  const entries = await readFixture();
  for (const entry of entries) {
    const title = await verifyOfficialSource(entry);
    await verifyHolidayCn(entry);
    console.log(`来源校验通过：${entry.year} 年《${title}》`);
  }
  console.log("官方通知与 holiday-cn 交叉校验全部通过。");
}

async function main() {
  const command = process.argv[2] ?? "check";
  switch (command) {
    case "generate":
      await generate();
      break;
    case "check":
      await check();
      break;
    case "verify-sources":
      await verifySources();
      break;
    default:
      console.error(
        [
          `未知命令：${command}`,
          "可用命令：",
          "  check           校验 fixture 与三端生成物",
          "  generate        根据 fixture 重新生成三端实现",
          "  verify-sources  联网复核国务院通知与 holiday-cn",
        ].join("\n"),
      );
      process.exitCode = 2;
  }
}

main().catch((error) => {
  console.error(`错误：${error.message}`);
  process.exitCode = 1;
});
