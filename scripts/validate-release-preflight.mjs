import { readFile } from "node:fs/promises";

const [tag] = process.argv.slice(2);
if (!/^v(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)$/.test(tag ?? "")) {
  throw new Error("用法：node scripts/validate-release-preflight.mjs v主版本.次版本.修订版本");
}
const version = tag.slice(1);
const root = new URL("../", import.meta.url);
const read = (path) => readFile(new URL(path, root), "utf8");
const [packageJson, androidGradle, macInfo, readme, notes] = await Promise.all([
  read("package.json").then(JSON.parse),
  read("android/app/build.gradle.kts"),
  read("macos/Resources/Info.plist"),
  read("README.md"),
  read(`.github/release-notes/${tag}.md`).catch(() => ""),
]);

const failures = [];
if (packageJson.version !== version) failures.push(`package.json 版本应为 ${version}`);
if (!androidGradle.match(new RegExp(`versionName\\s*=\\s*"${version.replaceAll(".", "\\.")}"`))) {
  failures.push(`Android versionName 应为 ${version}`);
}
if (!macInfo.includes(`<string>${version}</string>`)) failures.push(`macOS Info.plist 版本应为 ${version}`);
for (const [name, expected] of [
  ["稳定版下载章节", `## 下载 ${tag}`],
  ["顶部下载按钮", `>下载 ${tag}</a>`],
  ["Release 详情链接", `/releases/tag/${tag}`],
  ["macOS 下载链接", `releases/download/${tag}/Woo-Todo-${tag}-macos-arm64.dmg`],
  ["Android 下载链接", `releases/download/${tag}/Woo-Todo-${tag}-android.apk`],
  ["macOS 文件名", `[Woo-Todo-${tag}-macos-arm64.dmg](`],
  ["Android 文件名", `[Woo-Todo-${tag}-android.apk](`],
  ["当前稳定版文本", `当前稳定版是 [\`${tag}\`]`],
  ["安装教程版本", `\`${tag}\` 的安装后教程`],
]) {
  if (!readme.includes(expected)) failures.push(`README.md 缺少正确的${name}`);
}
if (!androidGradle.match(/versionCode\s*=\s*\d+/)) failures.push("Android versionCode 缺失");
if (!notes.trim()) failures.push(`缺少 .github/release-notes/${tag}.md`);
if (notes.includes("说明本次用户能感知的变更")) failures.push(`${tag} 发布说明仍是模板内容，尚未填写实际变更`);

if (failures.length) {
  console.error(`发布预检失败（${tag}）：`);
  for (const failure of failures) console.error(`- ${failure}`);
  process.exit(1);
}
console.log(`发布预检通过：${tag} 的源码版本、README 下载链接与发布说明一致`);
