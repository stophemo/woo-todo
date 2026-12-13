import { readFile, writeFile, copyFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const root = dirname(dirname(fileURLToPath(import.meta.url)));
const [tag] = process.argv.slice(2);
if (!/^v(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)$/.test(tag ?? "")) {
  throw new Error("用法：npm run prepare:release -- v主版本.次版本.修订版本");
}
const nextVersion = tag.slice(1);
const versionParts = (value) => value.split(".").map(Number);
const greater = (left, right) => {
  const a = versionParts(left);
  const b = versionParts(right);
  for (let index = 0; index < 3; index += 1) {
    if (a[index] !== b[index]) return a[index] > b[index];
  }
  return false;
};

const paths = {
  package: join(root, "package.json"),
  android: join(root, "android/app/build.gradle.kts"),
  macos: join(root, "macos/Resources/Info.plist"),
  readme: join(root, "README.md"),
  template: join(root, ".github/release-notes/TEMPLATE.md"),
  notes: join(root, `.github/release-notes/${tag}.md`),
};
const [packageText, androidText, macosText, readmeText] = await Promise.all([
  readFile(paths.package, "utf8"),
  readFile(paths.android, "utf8"),
  readFile(paths.macos, "utf8"),
  readFile(paths.readme, "utf8"),
]);
const packageJson = JSON.parse(packageText);
const currentVersion = packageJson.version;
if (!greater(nextVersion, currentVersion)) {
  throw new Error(`新版本 ${nextVersion} 必须高于当前版本 ${currentVersion}`);
}
if (!androidText.includes(`versionName = "${currentVersion}"`)) {
  throw new Error(`Android versionName 与 package.json 不一致（${currentVersion}）`);
}
if (!macosText.includes(`<string>${currentVersion}</string>`)) {
  throw new Error(`macOS Info.plist 与 package.json 版本不一致（${currentVersion}）`);
}
if (!readmeText.includes(`## 下载 v${currentVersion}`)) {
  throw new Error(`README.md 当前下载章节不是 v${currentVersion}，停止自动改写`);
}
try {
  await readFile(paths.notes);
  throw new Error(`${tag} 的发布说明已存在；为避免覆盖，请手动检查`);
} catch (error) {
  if (error.code !== "ENOENT") throw error;
}

const oldTag = `v${currentVersion}`;
const replacements = [
  [`releases/tag/${oldTag}`, `releases/tag/${tag}`],
  [`releases/download/${oldTag}/Woo-Todo-${oldTag}-macos-arm64.dmg`, `releases/download/${tag}/Woo-Todo-${tag}-macos-arm64.dmg`],
  [`releases/download/${oldTag}/Woo-Todo-${oldTag}-android.apk`, `releases/download/${tag}/Woo-Todo-${tag}-android.apk`],
  [`Woo-Todo-${oldTag}-macos-arm64.dmg`, `Woo-Todo-${tag}-macos-arm64.dmg`],
  [`Woo-Todo-${oldTag}-android.apk`, `Woo-Todo-${tag}-android.apk`],
  [`## 下载 ${oldTag}`, `## 下载 ${tag}`],
  [`下载 ${oldTag}`, `下载 ${tag}`],
  [`\`${oldTag}\` 正式版`, `\`${tag}\` 正式版`],
  [`\`${oldTag}\` 的安装后教程`, `\`${tag}\` 的安装后教程`],
  [`当前稳定版是 [\`${oldTag}\`]`, `当前稳定版是 [\`${tag}\`]`],
];
let nextReadme = readmeText;
for (const [before, after] of replacements) {
  if (!nextReadme.includes(before)) throw new Error(`README 版本模板缺少预期内容：${before}`);
  nextReadme = nextReadme.replaceAll(before, after);
}

const versionCodeMatch = androidText.match(/versionCode = (\d+)/);
if (!versionCodeMatch) throw new Error("Android build.gradle.kts 缺少 versionCode");
const nextVersionCode = Number(versionCodeMatch[1]) + 1;
const nextPackage = `${JSON.stringify({ ...packageJson, version: nextVersion }, null, 2)}\n`;
const nextAndroid = androidText
  .replace(`versionCode = ${versionCodeMatch[1]}`, `versionCode = ${nextVersionCode}`)
  .replace(
    `versionName = "${currentVersion}"`,
    `versionName = "${nextVersion}"`,
  );
const nextMacOS = macosText.replace(
  `<string>${currentVersion}</string>`,
  `<string>${nextVersion}</string>`,
);
if (nextPackage === packageText || nextAndroid === androidText || nextMacOS === macosText) {
  throw new Error("至少一个应用版本文件没有发生变化；停止写入以避免版本漂移");
}

await Promise.all([
  writeFile(paths.package, nextPackage),
  writeFile(paths.android, nextAndroid),
  writeFile(paths.macos, nextMacOS),
  writeFile(paths.readme, nextReadme),
  copyFile(paths.template, paths.notes),
]);
console.log(`已准备 ${tag}：同步三端版本号（Android versionCode ${versionCodeMatch[1]} → ${nextVersionCode}）、README 下载信息，并创建发布说明模板。`);
console.log(`下一步：编辑 ${paths.notes.replace(`${root}/`, "")}，运行 npm run validate:release -- ${tag}，检查后再提交与打 tag。`);
