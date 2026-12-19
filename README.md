# 文档网关（DocsGateway）

把 **腾讯文档 AI** 转换成 **OpenAI 兼容本地接口** 的 Android 原生应用。全部请求在手机本机完成，不需要电脑、不需要代理，也不上传账号或对话到第三方服务器。

- 纯 Kotlin 原生实现，**零第三方依赖**（无 AndroidX、无 Compose、无 OkHttp / Gson）
- 安装包约 200 KB，启动快、常驻内存低
- 内置 HTTP / SSE / JSON 协议栈与工具调用解析

## 功能

- **OpenAI 兼容网关**：默认监听 `http://127.0.0.1:8787/v1`（端口可改，可开启局域网访问）
  - `POST /v1/chat/completions`（流式 / 非流式、工具调用、图片输入、`usage`、取消）
  - `GET /v1/models`
  - `GET /healthz`
- **多账号**：可添加多个腾讯文档账号，Keystore AES-GCM 加密保存；可手动切换当前账号，也可用请求头 `x-tdocs-account` / 请求体 `account` 指定账号；当前账号失效会自动回退到其他可用账号
- **同一对话延续上下文**：本地工具连续发消息时复用上游会话，不再每条消息新开一个会话（`x-new-conversation: true` 可强制新开）
- **工具调用**：支持流式/非流式中解析工具调用 JSON 并返回标准 `tool_calls`，工具结果回合继续可用工具
- **模型**：`hy4-flash-free`（自动）、`deepseek-v4.1-flash`、`deepseek-v4-pro`
- **应用内更新**：设置页“检查更新”或启动后每天最多一次自动检查；应用内下载安装包、校验大小与 SHA-256，再校验包名/版本/签名后交给系统安装器确认安装；覆盖安装保留账号与设置

## 使用

1. 安装 APK（见仓库 Releases 或 [docs-gateway-updates](https://github.com/mod1900/docs-gateway-updates)）。
2. 打开应用 → “账号” → 添加账号，在腾讯文档登录页完成登录。
3. 回到“网关”页点击启动，状态变为“运行中”。
4. 在本地工具里填入：
   - Base URL：`http://127.0.0.1:8787/v1`
   - API Key：设置页里的 API Key（可复制）
5. 命令行示例：

```bash
curl http://127.0.0.1:8787/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer <你的 API Key>" \
  -d '{"model":"hy4-flash-free","stream":false,"messages":[{"role":"user","content":"你好"}]}'
```

可选请求头：`x-tdocs-account`（指定账号）、`x-tdocs-session`（会话 ID）、`x-new-conversation`（强制新会话）。

## 应用内更新

- 版本清单（公开仓库静态 JSON）：<https://github.com/mod1900/docs-gateway-updates>
  - 主地址：`https://raw.githubusercontent.com/mod1900/docs-gateway-updates/main/update.json`
  - 回退地址：`https://cdn.jsdelivr.net/gh/mod1900/docs-gateway-updates@main/update.json`
- 清单字段：`versionCode`、`versionName`、`apkUrl`、`apkUrls`（多个 HTTPS 镜像按序回退，支持 `.b64` Base64 文本镜像）、`sha256`、`sizeBytes`、`forceUpdate`、`notes`
- 更新流程：比较 `versionCode` → 下载 → 校验大小与 SHA-256 → 校验包名 `com.tdocs.gateway`、版本号、签名证书 → `PackageInstaller` 弹出系统安装确认（不静默安装）
- 首次更新需要允许“安装未知应用”，应用会跳到系统授权页，返回后自动继续；覆盖安装不会丢失账号数据

## 构建

环境：JDK 17、Android SDK（compileSdk 34、build-tools 34.0.0）。

```bash
./gradlew testDebugUnitTest assembleRelease
```

1. 在项目根目录创建 `local.properties`，写入 SDK 路径：

```properties
sdk.dir=/path/to/android-sdk
```

2. 如需签名的 release 包，可在 `local.properties`（或同名环境变量 `DOCS_GATEWAY_STORE_FILE` 等）中提供签名信息，**不要把签名文件和口令提交到仓库**：

```properties
docsgateway.storeFile=../keystore/your-release.jks
docsgateway.storePassword=******
docsgateway.keyAlias=your-alias
docsgateway.keyPassword=******
```

未配置签名时 `assembleRelease` 仍可构建，只是产物为未签名 APK。

单元测试覆盖协议解析、工具调用流式解析、HTTP 服务、更新清单解析与 Base64 镜像解码等（50 项）。

## 项目结构

```
app/src/main/kotlin/com/tdocs/gateway/
  core/      协议与网关内核：Engine、Prompt、Sse、ToolCalls、Upstream、Json、Quota…
  data/      账号库与加密、配置、额度、更新清单与 AppUpdater
  http/      本地 HTTP 服务与 OpenAI 协议适配
  service/   前台服务、开机自启
  ui/        原生 View 界面（网关 / 账号 / 日志 / 设置）
  MainActivity.kt / LoginActivity.kt / GatewayApp.kt
app/src/test/kotlin/com/tdocs/gateway/   纯 JVM 单元测试
```

## 隐私与风险提示

- 账号用于登录腾讯文档的 Cookie 使用 Android Keystore AES-GCM 加密保存，仅在本机使用；应用无遥测、无云同步。
- 使用个人账号 Cookie，频繁或异常调用可能触发上游风控，请合理自用。
- API Key 请仅自己使用；开启“局域网访问”时同一 Wi-Fi 下的设备可连接，注意网络安全。
- 协议来自对腾讯文档网页/桌面端接口的复刻，上游随时可能变更导致失效。

## 协议来源与致谢

接口协议参考开源项目 [magpie-tdocs](https://github.com/baijiu666/magpie-tdocs)，本项目为独立的纯 Kotlin 原始实现。

## License

[MIT](LICENSE)