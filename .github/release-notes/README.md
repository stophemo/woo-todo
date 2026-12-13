# 发布说明

每个正式版本对应一个 `${tag}.md`，例如 `v0.2.30.md`。只写变更内容，直接列条目即可；需要分类时自行使用 `###` 小节，不强制「功能变更 / 问题修复」。

## 准备正式发布

先用一条命令同步应用版本、README 下载信息并创建发布说明模板：

```bash
npm run prepare:release -- v0.2.38
```

脚本只修改本地文件，不会提交、打 tag、创建 Release 或部署官网。填写新生成的 `.github/release-notes/v0.2.38.md` 后，先运行：

```bash
npm run validate:release -- v0.2.38
```

正式发布工作流会再次执行同一预检；版本、README、发布说明、main 分支或 Vercel Deploy Hook 任一项缺失时，会在构建安装包前停止。官网版本号和下载文件由 Release 后的 Vercel 构建自动生成。

安装表、macOS 安装说明和「更新内容」标题会由 `.github/scripts/render-release-notes.sh` 在发布时自动生成，不需要手写。发布前可本地预览完整正文：

```bash
.github/scripts/render-release-notes.sh \
  v0.2.30 \
  .github/release-notes/v0.2.30.md \
  /tmp/release-notes.md
```

需要同时发布 Windows 版时，追加第四个参数 `true`。

`TEMPLATE.md` 是手写部分的模板，复制为新的 `${tag}.md` 后替换示例条目。
