# 多端同步（电脑 ⇄ 手机）

ClipboardX 可以通过一个**你自己部署的 Cloudflare 免费中转**，在 Windows / macOS / Linux 桌面端和 Android 之间同步剪贴板里的**文字和图片**。

- 不需要注册或登录：所有设备填同一个**匹配码**就会共享同一份记录。
- 中转跑在 Cloudflare Workers + Durable Objects 免费额度内，不需要绑卡。
- **数据不加密**（按“简单实现”的要求）。匹配码就是唯一凭据，请当作密码保管；不想同步的内容可以暂停监听或把对应应用加入黑名单。
- 桌面端同步默认关闭，开启前 ClipboardX 仍是纯离线应用。

## 1. 部署中转（约 3 分钟）

中转代码在仓库的 [`sync-server/`](../sync-server/)，部署细节（API 令牌部署、绑定域名、本地开发、API）见 [`sync-server/README.md`](../sync-server/README.md)。

需要 Node.js 22.19+ 和一个 Cloudflare 账号。

```bash
cd sync-server
npm install
npx wrangler login      # 浏览器里授权
npx wrangler deploy
```

部署完成会输出地址，例如 `https://clipboardx-sync.<你的子域>.workers.dev`，浏览器打开显示
`ClipboardX sync relay is running.` 即成功。

也可以用 GitHub Actions 部署：在仓库 Secrets 里添加 `CLOUDFLARE_API_TOKEN`（模板选 *Edit Cloudflare Workers*）和 `CLOUDFLARE_ACCOUNT_ID`，然后手动运行 **Deploy sync relay** 工作流。

> 国内网络访问 `workers.dev` 可能不稳定，建议在 Cloudflare 后台给 Worker 绑定一个自己的域名（Workers → 设置 → 域和路由）。

### 免费额度够不够

| 项目 | 免费额度 | 实际消耗 |
| --- | --- | --- |
| Worker 请求 | 10 万次 / 天 | 每复制一次约 1 次上传 + 每台设备 1 次拉取 |
| Durable Object | 10 万次请求、13,000 GB·s / 天 | 使用 WebSocket 休眠，空闲连接不计时长；心跳 `ping` 自动应答不计费 |
| 存储 | 5 GB | 每个匹配码只保留最近 100 条，单张图片 ≤ 10 MB |

## 2. 桌面端

设置 → **多端同步**：

1. 填“中转服务器”地址。
2. 点“生成”得到匹配码（或填入手机上已有的匹配码）。
3. 点“保存并连接”，再打开“启用多端同步”。状态显示“已连接”即可。

- 桌面端复制的文字、图片会自动上传。
- 其他设备发来的内容会进入历史记录，开启“收到后自动写入剪贴板”时可以直接 Ctrl+V。
- 来自其他设备的条目，来源显示为“设备名 · 同步”。

## 3. Android

从 [Releases](https://github.com/cai-jun-wei/ClipboardX/releases) 下载 `clipboardx-android.apk`（目前是调试签名，安装时需允许“未知来源”）。每次推送也会由 **Android APK** 工作流构建，或本地构建：

```bash
cd android
./gradlew assembleRelease   # 输出 app/build/outputs/apk/release/app-release.apk
```

首次打开填服务器地址和匹配码，点“开始同步”。

- **接收**：常驻通知保持连接，收到内容自动写入剪贴板（可在设置里关闭）。
- **发送**：Android 10 起系统禁止后台读剪贴板，所以手机端发送有三种方式：
  1. 打开 App（有新内容会自动发送），或点右下角“发送剪贴板”；
  2. 通知栏上的“发送剪贴板”按钮，或下拉快捷设置里添加“发送剪贴板”磁贴；
  3. 在任意 App 里选中文字或图片 → 分享 → ClipboardX。
- 点列表里的条目即可复制；长按展开长文本。

## 网络与代理

- **桌面端**：上传和拉取走 HTTPS，实时推送走 WebSocket，两者都会使用系统代理：先看环境变量 `HTTPS_PROXY` / `ALL_PROXY` / `HTTP_PROXY`，再看 Windows 系统代理（Clash、v2rayN 等开启“系统代理”时写入的设置）。支持 HTTP 代理和不带认证的 SOCKS5。`localhost`、`127.*` 不走代理。
- **自动回退**：WebSocket 连续两次连不上时，改为每 2 秒用 HTTPS 拉取一次新内容，状态仍显示“已连接”；5 分钟后再试 WebSocket。
- **Android**：使用系统代理设置（OkHttp 默认行为）。
- 国内直连 `workers.dev` 不稳定，最稳的办法是给 Worker 绑定自己的域名。

## 常见问题

| 现象 | 原因与处理 |
| --- | --- |
| “生成”能用，但提示 `连接失败：connection timed out` | v0.3.5 及以前 WebSocket 不走系统代理。升级到 v0.3.6+；或绑定自定义域名 |
| `HTTP 404` / `room not found` | 服务器地址填错（多了路径），只填域名部分，如 `https://clipboardx-sync.xxx.workers.dev` |
| 两台设备都“已连接”但收不到 | 匹配码不一致；或接收端关了“收到后自动写入剪贴板”（内容只进历史） |
| 图片没同步 | 关闭了“同步图片”，或图片超过 10 MB |
| 手机复制后电脑没收到 | Android 10+ 不能后台读剪贴板，见上文三种发送方式 |

## 中转 API

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/pair` | 生成新匹配码 |
| GET | `/api/rooms/{code}/items?since=&limit=` | 拉取记录（元数据 + 文字） |
| POST | `/api/rooms/{code}/items` | 发文字：JSON `{device, device_name, text}`；发图片：原始字节 + `Content-Type: image/*` + `X-Device` / `X-Device-Name` 头 |
| GET | `/api/rooms/{code}/items/{id}/image` | 下载图片 |
| DELETE | `/api/rooms/{code}/items` | 清空该匹配码的记录 |
| GET | `/api/rooms/{code}/ws?device=` | WebSocket，推送 `{"type":"item","item":{...}}`；发送 `ping` 收到 `pong` |

匹配码规则：6–16 位 `A-Z` / `2-9`，大小写和空格、短横线不敏感。完整说明见 [`sync-server/README.md`](../sync-server/README.md#api)。
