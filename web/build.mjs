import { cp, mkdir, readFile, rm, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const REPOSITORY = "stophemo/woo-todo";
const SOURCE_DIR = dirname(fileURLToPath(import.meta.url));
const OUTPUT_DIR = join(SOURCE_DIR, "dist");
const STATIC_FILES = ["index.html", "styles.css", "app.js", "robots.txt", "sitemap.xml"];
const STATIC_DIRS = ["assets"];
function mirroredAssets(tag) {
  return [
    ["Woo-Todo-android.apk", `Woo-Todo-${tag}-android.apk`],
    ["Woo-Todo-macos-arm64.dmg", `Woo-Todo-${tag}-macos-arm64.dmg`],
  ];
}

async function withRetries(label, action, attempts = 3) {
  for (let attempt = 1; ; attempt += 1) {
    try {
      return await action();
    } catch (error) {
      if (attempt >= attempts) {
        throw new Error(`${label}失败（已尝试 ${attempts} 次）：${error.message}`);
      }
      console.warn(`${label}失败，${attempt * 2} 秒后重试：${error.message}`);
      await new Promise((resolve) => setTimeout(resolve, attempt * 2_000));
    }
  }
}

async function resolveLatestTag() {
  return withRetries("解析最新 Release", async () => {
    const response = await fetch(`https://github.com/${REPOSITORY}/releases/latest`, {
      redirect: "manual",
      headers: { "User-Agent": "woo-todo-web-build" },
      signal: AbortSignal.timeout(30_000),
    });
    const location = response.headers.get("location");
    if (!location) {
      throw new Error(`HTTP ${response.status}`);
    }
    const match = new URL(location).pathname.match(
      new RegExp(`^/${REPOSITORY}/releases/tag/(v\\d+\\.\\d+\\.\\d+)$`),
    );
    if (!match) {
      throw new Error(`地址不符合预期：${location}`);
    }
    return match[1];
  });
}

async function download(url, destination) {
  const response = await fetch(url, {
    headers: { "User-Agent": "woo-todo-web-build" },
    signal: AbortSignal.timeout(180_000),
  });
  if (!response.ok || !response.body) {
    throw new Error(`下载失败：${url}（HTTP ${response.status}）`);
  }
  const expected = Number(response.headers.get("content-length"));
  const bytes = new Uint8Array(await response.arrayBuffer());
  if (bytes.byteLength === 0) {
    throw new Error(`下载为空：${url}`);
  }
  if (Number.isFinite(expected) && expected > 0 && bytes.byteLength !== expected) {
    throw new Error(`下载不完整：${url}`);
  }
  await writeFile(destination, bytes);
}

async function main() {
  const tag = await resolveLatestTag();
  const version = tag.slice(1);

  await rm(OUTPUT_DIR, { recursive: true, force: true });
  await mkdir(join(OUTPUT_DIR, "downloads"), { recursive: true });

  await Promise.all(
    STATIC_FILES.map((name) => cp(join(SOURCE_DIR, name), join(OUTPUT_DIR, name))),
  );
  await Promise.all(
    STATIC_DIRS.map((name) =>
      cp(join(SOURCE_DIR, name), join(OUTPUT_DIR, name), { recursive: true }),
    ),
  );

  const html = (await readFile(join(SOURCE_DIR, "index.html"), "utf8")).replaceAll(
    "{{RELEASE_VERSION}}",
    version,
  );
  if (html.includes("{{")) {
    throw new Error("index.html 仍包含未替换的占位符");
  }
  await writeFile(join(OUTPUT_DIR, "index.html"), html);

  await Promise.all(
    mirroredAssets(tag).map(async ([stableName, assetName]) => {
      const url = `https://github.com/${REPOSITORY}/releases/download/${tag}/${assetName}`;
      await withRetries(`下载 ${assetName}`, () =>
        download(url, join(OUTPUT_DIR, "downloads", stableName)),
      );
      console.log(`已镜像 ${assetName} -> downloads/${stableName}`);
    }),
  );

  console.log(`官网构建完成：${tag}`);
}

main().catch((error) => {
  console.error(error.message);
  process.exit(1);
});
