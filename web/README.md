# Vercel 主页

这是 woo-todo 的产品主页，线上地址为 <https://woo-todo.vercel.app>。

## 目录

- `index.html`：页面结构、搜索/社交元数据与 `{{RELEASE_VERSION}}` 版本占位符。
- `styles.css`：响应式样式与视觉场景。
- `app.js`：首屏演示任务的进度交互。
- `assets/`：品牌图标与 Open Graph 分享图。
- `build.mjs`：构建时解析 GitHub 最新 Release，注入版本号，并把 APK / DMG 镜像到 `dist/downloads/`。
- `vercel.json`：构建命令、输出目录、路由与安全响应头。

## 本地预览

需要 Node.js 22+。在仓库根目录执行：

```bash
node web/build.mjs
npx serve web/dist
```

构建会从 GitHub 下载最新 Release 的 APK 与 DMG，需要网络。

## 部署

Vercel 项目根目录已配置为 `web/`，构建命令与输出目录由 `vercel.json` 指定。推送到 `main` 后会自动产生生产部署；需要手动发布时执行：

```bash
vercel deploy --cwd web --prod
```

发布前先运行 `npm run prepare:release -- v主版本.次版本.修订版本`：脚本同步 `package.json`、Android、macOS 与 README 的正式版下载信息，并创建 GitHub Release 说明模板；编辑模板后再检查。GitHub Actions 预检会验证源码版本与 tag 一致、README 下载信息已更新、发布说明不是未填写模板、tag 已进入 `main`，且官网 Deploy Hook 已配置；漏项会在构建安装包前失败。GitHub Release 创建完成后，流程调用仓库 Secret `VERCEL_DEPLOY_HOOK` 触发官网重新构建；主页版本号和下载镜像由 `build.mjs` 从 GitHub 最新正式 Release 自动生成，不需要手工改主页版本。

页面不包含追踪脚本，也不需要安装依赖。
