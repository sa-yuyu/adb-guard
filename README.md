# ADB Guard

基于独立 Root 守护进程（`libsu` `CATEGORY_DAEMON_MODE`）的 Android 无线 ADB 透明代理网关、密钥管理与操作审计工具。

## 核心特性

- **独立 `uid 0` Root 守护进程常驻**：参考 [NetPilot](https://github.com/sa-yuyu/netpilot) 架构，TCP 代理、RSA 验签、防火墙隔离与 SQLite 日志全部运行在独立 `uid 0` 守护进程中。划掉应用卡片、系统回收后台或强行停止界面均不影响无线 ADB 代理与日志记录；重开应用通过同步 `ContentProvider` 直投 Binder 实现毫秒级回连。
- **精确识别每个在线设备对应的公钥**：透明转发外部监听端口（默认 `5555`）至系统 `adbd` 的内部高位端口（默认在 `20000~31999` 随机挑选空闲端口，支持在设置中自定义监听端口与固定转发端口）。在明文 `A_AUTH` 握手阶段对客户端签名执行本地 RSA 验签，实时展示每台在线主机的 **IP、公钥备注/标识、MD5 指纹、在线时长、流量与最近指令**，并支持**单设备精准踢下线**。
- **双栈 + UID 防火墙隔离**：开启网关前通过独立自定义链（`ADB_GUARD_IN` / `ADB_GUARD_OUT`）在 `iptables` 与 `ip6tables` 拦截外部对内部端口的直连，并仅放行 `uid 0` 访问 `127.0.0.1:<内部端口>`，防止局域网或本机其他应用绕过代理。关闭网关时自动清空并删除自定义链。
- **ADB 授权密钥管理**：
  - 读取 `/data/misc/adb/adb_keys`，解析 RSA 位数与 Android 一致的 MD5 指纹。
  - 支持粘贴文本或通过系统文件选择器导入 `.pub` 文件，写入前严格校验公钥结构并去重，采用原子替换（保留 `.bak` 备份）并自动修复 `system:shell`、`0640` 与 SELinux 上下文（`restorecon`）。
  - 支持自定义设备备注、单条删除、清空全部，以及**无线单独禁用/启用**（禁用时自动断开该密钥当前在线会话，且不破坏 USB 授权）。
  - 设置页支持一键**禁用 ADB 密钥 7 天自动过期**（`adb_allowed_connection_time = 0`）。
- **操作审计日志**：本地 SQLite 持久化记录连接上下线、手动踢下线、未知密钥/禁用密钥拦截、管理变更，以及 `A_OPEN`（`shell` / `exec` / `forward` / `reboot`）与 `sync`（文件上传/下载路径）操作日志，支持按分类筛选。
- **原生 TCP 5555 检测与平滑接管**：自动检测已开启但未受代理托管的原生 `service.adb.tcp.port`，支持一键接管至安全代理；启动异常时自动回滚恢复原端口。
- **Material Design 3 界面与系统集成**：支持浅色/深色主题与 Material You 动态取色、下拉快捷设置磁贴（Quick Settings Tile）、带「停止无线 ADB」按钮的常驻通知以及可选开机自启。
- **零系统分区修改 & 极简权限**：不修改 `/system`、不替换 `adbd`、不关闭 SELinux；应用清单不申请 `INTERNET` 和 `FOREGROUND_SERVICE` 权限。

## 运行前提

- Android 10+（`minSdk = 29`，`targetSdk = 35`）
- 已授予 Root 权限（KernelSU / Magisk / APatch）

## 项目结构

```text
app/src/main/
├── aidl/com/adbguard/app/root/      # IAdbGuardRoot / IAdbGuardCallback IPC 接口
└── java/com/adbguard/app/
    ├── domain/
    │   ├── crypto/                  # Android RSA 公钥解析与 ADB AUTH 签名验证
    │   ├── protocol/                # ADB 协议头、A_OPEN 与 sync 路径解析
    │   ├── codec/                   # Daemon 状态与日志 JSON 编解码
    │   └── model/                   # 领域模型
    ├── data/
    │   ├── root/                    # uid 0 / libsu 命令执行器与双栈防火墙控制
    │   ├── proxy/                   # ADB TCP 透明代理与会话管理
    │   ├── repo/                    # 网关编排与 adb_keys 原子读写仓库
    │   ├── db/                      # SQLite 操作审计日志
    │   ├── net/                     # 局域网 IPv4 枚举与空闲端口分配
    │   └── store/                   # 配置持久化
    ├── root/                        # uid 0 RootService 守护进程、DirectBinderProvider 与 UI Bridge
    ├── service/                     # 快捷设置磁贴、常驻通知、开机自启
    └── ui/                          # Material Design 3 (Jetpack Compose) 四页界面
```

## 构建与测试

### 1. 环境准备

在项目根目录创建 `local.properties`（已在 `.gitignore` 中忽略，勿提交）：

```properties
sdk.dir=/path/to/android-sdk
```

如需签名构建，可在 `local.properties` 中追加：

```properties
signing.storeFile=/path/to/release.keystore
signing.storePassword=your_store_password
signing.keyAlias=your_key_alias
signing.keyPassword=your_key_password
```

也支持通过环境变量 `ADBGUARD_STORE_FILE`、`ADBGUARD_STORE_PASSWORD`、`ADBGUARD_KEY_ALIAS`、`ADBGUARD_KEY_PASSWORD` 传入。

### 2. 编译与测试命令

```bash
# 运行 JVM 单元测试（RSA 验签与 ADB 协议解析）
./gradlew :app:testDebugUnitTest

# 构建 Debug APK
./gradlew :app:assembleDebug

# 构建 Release APK（已启用 R8 混淆与资源压缩）
./gradlew :app:assembleRelease :app:lintVitalRelease
```

## 安全说明

- 传统 ADB over TCP 通信本身为明文协议，建议仅在可信局域网或 VPN（如 WireGuard / Tailscale）环境下使用，并建议在设置中开启 **「拦截未知新设备」** 与 **「本机 UID 防火墙隔离」**。
- 代理不会修改或关闭系统原生 ADB 身份认证机制，所有连接仍须通过系统 `adbd` 与本地代理双重 RSA 验签。
