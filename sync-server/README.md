# clipboardx-sync（Cloudflare 中转）

ClipboardX 多端同步用的中转服务，跑在 Cloudflare Workers + Durable Objects 的**免费计划**上。
完整使用说明见 [`docs/SYNC.md`](../docs/SYNC.md)。

## 原理

```
桌面端 / 手机 ──HTTPS 上传──▶ Worker ──按匹配码路由──▶ Durable Object「Room」
      ▲                                                     │ SQLite 存最近 100 条
      └──────────── WebSocket 推送新条目 ◀──────────────────┘
```

- 每个匹配码对应一个 `Room`（Durable Object，SQLite 存储，免费计划可用）。
- 文字直接存表；图片按 1 MB 分片存 BLOB（SQLite 单个 BLOB 上限 2 MB），单张 ≤ 10 MB。
- 每个房间只保留最近 100 条，旧的自动删除。
- WebSocket 使用休眠 API：空闲连接不计 Durable Object 时长；`ping` 由运行时自动回 `pong`，不唤醒对象。
- **不加密、无账号**：匹配码就是唯一凭据。

## 文件

| 文件 | 说明 |
| --- | --- |
| `src/index.ts` | Worker 入口（路由、`/api/pair`）和 `Room` Durable Object（存储、推送） |
| `wrangler.toml` | Worker 名称 `clipboardx-sync`、`ROOMS` 绑定、`new_sqlite_classes` 迁移 |
| `package.json` | `npm run dev` / `npm run deploy` / `npm run typecheck` |

## 部署

需要 Node.js **22.19+**（wrangler 4 的要求）。

### 方式一：浏览器授权

```bash
cd sync-server
npm install
npx wrangler login
npx wrangler deploy
```

### 方式二：API 令牌（无浏览器 / CI）

1. Cloudflare 后台 → 我的个人资料 → API 令牌 → 创建令牌 → 模板 **编辑 Cloudflare Workers**。
2. 记下账户 ID（Workers 和 Pages 概览页右侧）。
3. 部署：

```bash
cd sync-server
npm install
CLOUDFLARE_API_TOKEN=<令牌> CLOUDFLARE_ACCOUNT_ID=<账户ID> npx wrangler deploy
```

第一次用 Workers 的账号需要先在后台注册一个 `workers.dev` 子域（Workers 和 Pages → 概览），否则会报 `You need a workers.dev subdomain`。

### 方式三：GitHub Actions

仓库 Settings → Secrets and variables → Actions 添加 `CLOUDFLARE_API_TOKEN`、`CLOUDFLARE_ACCOUNT_ID`，
然后在 Actions 手动运行 **Deploy sync relay**（`.github/workflows/sync-server.yml`）。改动 `sync-server/` 推到 main 时该工作流也会做类型检查。

部署成功后打开 `https://clipboardx-sync.<子域>.workers.dev`，看到 `ClipboardX sync relay is running.` 即可。

### 绑定自己的域名（国内推荐）

`*.workers.dev` 在中国大陆经常连不上。域名托管在 Cloudflare 的话：
Workers 和 Pages → `clipboardx-sync` → 设置 → 域和路由 → 添加 → 自定义域，例如 `clip.example.com`，
客户端里的服务器地址改成 `https://clip.example.com` 即可，不用重新部署。

## 本地开发

```bash
cd sync-server
npm install
npx wrangler dev --port 8787      # http://127.0.0.1:8787
npm run typecheck
```

桌面端服务器地址填 `http://127.0.0.1:8787`；Android 模拟器填 `http://10.0.2.2:8787`。

端到端测试见 `.github/workflows/e2e.yml`：默认在 CI 里起本地中转，手动运行时可在 `server` 输入框填已部署的地址，
会额外测一次「WebSocket 走 HTTP 代理」。

## API

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/` | 健康检查，返回纯文本 |
| POST | `/api/pair` | 生成新匹配码 `{"code":"XXXXXXXX"}` |
| GET | `/api/rooms/{code}/items?since=&limit=` | `since>0` 拉取 `id > since` 的记录；`since=0` 返回最新的 `limit` 条（元数据 + 文字）。`limit` 默认 50、最大 100 |
| POST | `/api/rooms/{code}/items` | 发文字：JSON `{device, device_name, text}`（≤ 256 KB）；发图片：原始字节 + `Content-Type: image/*` + `X-Device` / `X-Device-Name` 头（URL 编码） |
| GET | `/api/rooms/{code}/items/{id}/image` | 下载图片原始字节 |
| DELETE | `/api/rooms/{code}/items` | 清空该匹配码的记录 |
| GET | `/api/rooms/{code}/ws?device=` | WebSocket；服务器推送 `{"type":"item","item":{...}}`；客户端发 `ping` 收到 `pong` |

记录格式：

```json
{ "id": 42, "kind": "text", "text": "你好", "mime": null, "size": 6,
  "device": "<设备ID>", "device_name": "win-boshi", "created_at": 1765700000000 }
```

匹配码规则：6–16 位 `A-Z` / `2-9`（去掉易混的 I、L、O、0、1），客户端会转大写并去掉空格和短横线。

## 免费额度

| 项目 | 免费额度 | 实际消耗 |
| --- | --- | --- |
| Worker 请求 | 10 万次 / 天 | 每复制一次约 1 次上传 + 每台设备 1 次拉取 |
| Durable Object | 10 万次请求、13,000 GB·s / 天 | 休眠 WebSocket 空闲不计时长 |
| 存储 | 5 GB | 每个匹配码最多 100 条，单张图片 ≤ 10 MB |

客户端在 WebSocket 连不上时会改用每 2 秒一次的 HTTPS 拉取，这会多消耗请求数（约 4.3 万次 / 天 / 设备，仅在回退期间），仍在免费额度内，但多台设备长期处于回退状态时要留意。
