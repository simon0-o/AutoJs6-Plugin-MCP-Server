# AGENTS.md

Project analysis, architecture notes, invariants, and verification commands for **AutoJs6-Plugin-MCP-Server**.

## 1. Project Overview

- **Package / Application ID**: `io.github.supermonster003.autojs6.plugin.mcp.server`
- **Plugin Identity**: `plugin_id = "mcp-server"`, `engine = "mcp-server"`, `variant = "default"`, minimum AutoJs6 host build `5298` (`6.8.0`).
- **Version & SDKs** (`version.properties`, `gradle/libs.versions.toml`):
  - Current version: `1.3.1` (`VERSION_BUILD=269`)
  - `minSdk = 24`, `compileSdk = 37`, `targetSdk = 37`, JDK `21+` (max supported `26`)
  - Ktor CIO (`ktor = 3.5.1`), MCP Kotlin SDK (`mcp-kotlin-sdk = 0.15.0`), Jetpack Compose BOM `2026.09.00` + `activity-compose = 1.12.2` (used only for `ReleaseHistoryActivity`), ZXing `core = 3.5.4` (QR code encoding).
- **Purpose**: Turns an Android device running AutoJs6 into a stateful Streamable HTTP MCP server (`http://<host>:<port>/mcp`, default port `9637`, loopback `127.0.0.1` by default). The plugin hosts the HTTP listener and MCP protocol surface; all device automation, UI inspection, screenshots, file access, scripts, and AutoJs6 sub-plugin tools run in the AutoJs6 host process over Binder (`IHostCapabilityBroker` / `IMcpHostCapabilityBroker`).

## 2. Multi-Process Architecture

Components are split across two Android processes (verified by `ManifestContractTest`):

1. **Main process** (default process):
   - `McpServerPluginInfoService`: responds to `org.autojs.plugin.INFO` (category `mcp-server`, `org.autojs.permission.PLUGIN`).
   - `WakeActivity`: responds to `org.autojs.plugin.action.WAKE` (`org.autojs.permission.PLUGIN`).
   - `LocalNetworkPermissionActivity`: handles Android 17+ (`SDK_INT >= 37`) `ACCESS_LOCAL_NETWORK` permission prompts (`org.autojs.permission.PLUGIN`).
   - `ui.McpServerSettingsActivity`: native Android `View`/`Activity` settings UI extending `SettingsPageActivity` (`org.autojs.permission.PLUGIN`, action `org.autojs.plugin.mcp.server.action.OPEN_SETTINGS`).
   - `ui.ReleaseHistoryActivity`: non-exported Jetpack Compose activity showing release history.

2. **`:mcp_server` process**:
   - `McpServerPluginService`: host-facing AIDL service (`org.autojs.plugin.MCP_SERVER`, `IMcpServerPlugin`, `org.autojs.permission.PLUGIN`). `openServer` / `openServerV2` verify caller signature via `HostCallerVerifier`.
   - `McpServerService`: `specialUse` foreground service guarded by `android.permission.DUMP` (allows `adb shell` start/stop/dumpsys in dev while blocking third-party apps).
   - `host.McpServerRuntime`: singleton coordinator in `:mcp_server` owning `McpHttpServer`, `HostSession`, `ToolRegistry`, `PluginFamilyProbe`, `PackageChangeWatcher`, `HostSnapshots`, idle auto-stop, and foreground service lifecycle.
   - `ui.PairingConfirmActivity`, `ui.PairingDecisionReceiver`, `ui.McpSettingsReceiver`: unexported UI/broadcast components inside `:mcp_server`.
   - `transfer.SettingsTransferProvider`: `ContentProvider` (`${applicationId}.autojs6.settings`, `org.autojs.permission.PLUGIN`, `restartProcessAfterImport = true`) implementing AutoJs6 settings export/import contract v1.

3. **Cross-process state (`store/`)**:
   - Main process UI and `:mcp_server` share state via `ProcessSharedFile` (file-locked atomic writes) for `config.json` (`ServerConfigStore`), `tool_groups.json` (`ToolPermissionStore`), `paired_clients.json` (`PairedClientStore`), `token.json` (`TokenStore`, AES-GCM Keystore-wrapped under `no_backup`), `lifecycle.json` (`ServerLifecycleStore`), `status.json` (`ServerStatusStore`), and `plugin_tools.json` (`PluginToolsSnapshotStore`).
   - `McpServerSettingsActivity` persists config/permissions and sends explicit broadcasts to `McpSettingsReceiver` (`APPLY`, `STOP`, `REFRESH`, `SHOW_PENDING_PAIRING`) to update the live `:mcp_server` runtime.

## 3. Package Map (`app/src/main/java/io/github/supermonster003/autojs6/plugin/mcp/server/`)

- Root: `McpServerPlugin`, `McpServerPluginInfo`, `McpServerPluginInfoService`, `McpServerPluginRuntimeInfo`, `McpServerPluginService`, `McpServerService`, `WakeActivity`, `DevicePingTool`, `LocalNetworkAccess`, `LocalNetworkPermissionActivity`.
- `bridge/`: `BridgeTransport`, `BinderBridgeTransport`, `HostBridgeClient`, `BridgeEnvelope`, `ToolFailure`.
- `host/`: `McpServerRuntime`, `HostSession`, `SessionConfig`, `HostBundles`, `HostCallerVerifier`, `HostContractVersion`, `PackageChangeWatcher`, `AndroidImageAnnotator`.
- `server/`: `McpHttpServer`, `McpServerFactory`, `McpTransport`, `RequestGate`, `HostHeaders`, `AuthInterceptor`, `BearerTokens`, `PairingGate`, `PairingInterceptor`, `PairingCoordinator`, `RateLimiter`, `RateLimitInterceptor`, `RequestBodyChecks`, `ToolGateInterceptor`, `SseStreamableMount`, `SseEventStore`, `SessionRegistry` (`SessionLimits` / `SessionTable`), `LanAddressWatcher`, `LanAddresses`, `LanReminder`, `BindFailures`, `BackgroundRestriction`, `IdleStopMonitor`, `ServerStatus`, `McpErrors`.
- `store/`: `ServerConfig`, `ServerConfigStore`, `TokenStore`, `PairedClientStore`, `PairedClientCodec`, `ToolPermissionStore` (in `tools/`), `ServerStatusStore`, `ServerLifecycleStore`, `PluginToolsSnapshotStore`, `ProcessSharedFile`.
- `tools/`: `ToolCatalog`, `ToolRegistry`, `CatalogToolExecutor`, `ToolPermissions`, `ToolPermissionStore`, `ToolGroup`, `ToolSpec`, `ToolFlow`, `ToolArguments`, `ToolResults`, `PathAccess`, `WorkspacePath`, `HostSnapshots`, and domain tool builders (`UiTools`, `ScreenTools`, `FileTools`, `DeviceTools`, `ShellTools`, `ScriptTools`, `RegisteredScriptTools`, `OcrTools`, `BarcodeTools`, `OpenCvTools`, `PinyinTools`, `Pinyin4j`/in `PinyinTools`, `MediaInfoTools`, `PluginFamilies`, `PluginToolSpecs`, `PluginToolInvocations`, `PluginToolsReport`).
- `resources/` & `prompts/`: `ResourceCatalog`, `ResourceUri`, `PromptCatalog`.
- `transfer/`: `McpSettingsTransfer`, `SettingsTransferProvider`.
- `ui/`: `McpServerSettingsActivity`, `SettingsPageActivity`, `McpSettingsReceiver`, `PairingConfirmActivity`, `PairingDecisionReceiver`, `ClientConfigSnippet`, `ClientConfigQr`, `HostAppearance`, `PageColors`, `ReleaseHistory`, `ReleaseHistoryActivity`, `ui/compose/`.

## 4. HTTP Request Pipeline & Security Model

In `server/McpTransport.kt` (`mcpServerModule`), Ktor intercepts run in strict order ahead of `mcpStreamableSse(path)`:

1. **`RequestGate` (`installRequestGate`)**:
   - Validates `Host` header against `GatePolicy.allowedHosts` (DNS rebinding protection; SDK's built-in validator is disabled because LAN/virtual-LAN addresses change dynamically).
   - Validates `Origin` header (must be loopback; CORS headers & `OPTIONS` preflight only enabled when `developerMode = true`).
   - Enforces max body size (`1 MiB`), max JSON nesting depth (`RequestBodyChecks`), and rejects duplicate JSON-RPC IDs (`400` / `413` / `403`).
2. **`AuthInterceptor` (`installBearerAuth`)**: requires `Authorization: Bearer <token>` matching `TokenStore.current()`.
3. **`IdleStopMonitor` (`installActivityMarker`)**: tracks last authenticated request activity for `idleStopMinutes`.
4. **`RateLimitInterceptor` (`installRateLimit`)**: enforces per-client limits including 30 screenshots/minute shared across `screen_capture` and `"screen"` inputs to OCR/Barcode/OpenCV/plugin tools.
5. **`PairingInterceptor` (`installPairingGate`)**: gates `tools/call`, `resources/read`, `resources/subscribe`, `prompts/get` by `ClientIdentity` (`name` + `AddressClass`: `LOOPBACK` vs `LAN`), prompting the user on-device via `PairingCoordinator` (`PairingConfirmActivity` + notification).
6. **`ToolGateInterceptor` (`installToolGate`)**: enforces `ToolGroup` switches, `allowShellRoot`, `allowSharedStorageRead`, and per-plugin switches before requests reach the MCP SDK.

Other security boundaries:
- `allowBackup="false"`, `fullBackupContent="false"`, `dataExtractionRules` blocks backups/transfers.
- `@xml/network_security_config` denies outbound cleartext everywhere except `localhost` and `127.0.0.1` (used only by instrumentation tests; the server opens no outbound client connections).
- Secrets (`token.json` and `ClientConfigSnippet` dialogs) use `FLAG_SECURE`, disable autofill/content capture, mark clipboard copies `EXTRA_IS_SENSITIVE` on API 33+, and never write tokens, request bodies, file contents, or screenshots to `logcat`.

## 5. Build System & Host API AAR Lock

- `app/build.gradle.kts` locks three host AARs in `libs/` (`common-plugin-api.aar`, `host-capability-api.aar`, `mcp-server-api.aar`) against `locks/host-api-aars.lock` via exact SHA-256 verification at Gradle configuration time.
- Shared build plugins (`io.github.supermonster003.autojs6-platform-versions`, `io.github.supermonster003.autojs6-native-alignment`) and `build-logic/` manage versions and 16 KB ELF alignment.
- Release builds run `verifyReleaseNativeLibraries`: the APK has no own native code and must contain **only** `lib/{arm64-v8a,armeabi-v7a,x86_64,x86}/libandroidx.graphics.path.so` stored uncompressed (`ZipEntry.STORED`).

## 6. Critical Invariants & Pitfalls

1. **ASCII-Only Punctuation (`ApplicationTextPunctuationTest`)**:
   - Every `.xml`, `.md`, and `.json` file under `app/src/main`, `.changelog`, `.readme`, `README.md`, and `ROADMAP.md` MUST NOT contain non-ASCII punctuation (`codePoint > 0x7F` with Unicode punctuation categories, except `U+00B7` `·`).
   - Always use ASCII punctuation (`.`, `,`, `:`, `;`, `?`, `!`, `-`, `(`, `)`, `"`, `'`) even inside Chinese/Japanese/Korean/Arabic/etc. strings in `values*/strings.xml` and `.readme`/`.changelog` JSON files.
2. **Localized String Parity**:
   - All 11 `app/src/main/res/values*/strings.xml` directories (`values`, `values-en`, `values-zh`, `values-zh-rHK`, `values-zh-rTW`, `values-ja`, `values-ko`, `values-fr`, `values-es`, `values-ru`, `values-ar`) must stay in sync with matching keys and format placeholders (`%1$s`, `%1$d`, etc.).
   - `app/build.gradle.kts` sets `lint { abortOnError = true }`.
3. **Generated Documentation (`.python/generate_markdown.py`)**:
   - Never hand-edit `README.md`, `.readme/README-*.md`, `app/src/main/assets/doc/CHANGELOG*.md`, or `app/src/main/res/raw*/plugin_instruction.md`.
   - Edit only `.readme/*.json`, `.readme/template_*.md`, `.changelog/*.json`, `.changelog/template_changelog.md`, then regenerate and verify with `python3 .python/generate_markdown.py --check`.
4. **Manifest Contract (`ManifestContractTest`)**:
   - Strictly asserts the exact list and order of `<activity>`, `<service>`, `<receiver>`, `<provider>`, permissions, and `<meta-data>` entries in `AndroidManifest.xml`.
5. **Accessibility (`McpServerSettingsAccessibilityTest`)**:
   - Every clickable/editable view in `McpServerSettingsActivity` must have non-blank text or `contentDescription`.
   - Card titles must remain accessibility headings (`API >= 28`).
   - Keyboard `Tab` traversal must reach every enabled visible `Button`, back button, and overflow button.

## 7. Remote / Virtual LAN Access Architecture (Tailscale, WireGuard, ZeroTier, etc.)

### Why virtual/overlay LANs were previously blocked

1. **`LanAddressWatcher.currentAddresses()`** filtered interfaces with `it.isUp && !it.isLoopback && !it.isPointToPoint && it.supportsMulticast()`. Overlay VPN interfaces on Android (Tailscale `tun0`, WireGuard `tun0`/`wg0`, Clash/Sing-box TUN, corporate VPNs) are `POINT_TO_POINT` and/or lack `supportsMulticast()`, so their IPv4 addresses (such as Tailnet CGNAT `100.64.0.0/10`) were never added to `GatePolicy.allowedHosts` or displayed in settings/endpoints.
2. **`ConnectivityManager.NetworkCallback` registration** used `NetworkRequest.Builder().build()`, which on Android implicitly adds `NET_CAPABILITY_NOT_VPN` — so VPN appearance/loss/link changes never triggered `onChanged`.
3. **`RequestGate`** enforces `Host` header membership in `GatePolicy.allowedHosts`. Even when listening on `0.0.0.0` (`BindScope.LAN`), requests arriving over Tailscale (`Host: 100.64.x.x:9637` or MagicDNS `Host: phone.tailnet.ts.net:9637`) were rejected with `403 Forbidden (Host not allowed)`.
4. **`ServerConfig.extraAllowedHosts`** already existed in config/transfer/gate logic for custom hostnames (mDNS, MagicDNS, reverse proxy hostnames), but had no editing UI in `McpServerSettingsActivity` and was not included in `McpHttpServer.endpointUrls`.

### How virtual LAN + custom hostname support works

- **`ServerConfig.allowVirtualLan`** (`allow_virtual_lan`, default `false`) + **`BindScope.LAN`**:
  - Opt-in switch in Network settings ("Allow virtual network / VPN addresses", with confirmation warning) that only applies when `BindScope.LAN` is enabled.
  - Pure filtering rules in `server/LanAddresses.kt` (unit-tested on JVM) allow private RFC 1918 (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`) and RFC 6598 CGNAT (`100.64.0.0/10`, used by Tailscale/Headscale/NetBird/EasyTier) IPv4 addresses from non-cellular, non-pseudo tunnel/VPN interfaces and Android `TRANSPORT_VPN` networks, while still rejecting cellular data interfaces (`rmnet*`, `ccmni*`, `TRANSPORT_CELLULAR`), public IPv4s, and RFC 2544 fake-IPs (`198.18.0.0/15`).
  - `LanAddressWatcher` removes `NET_CAPABILITY_NOT_VPN` from its `NetworkRequest` when `includeVirtualLan = true` so VPN up/down updates `GatePolicy` and UI endpoints live.
- **Custom allowed hostnames (`ServerConfig.extraAllowedHosts`)**:
  - Editable directly from the Network settings card (up to 8 hostnames or IPs, e.g. Tailscale MagicDNS `phone.tail1234.ts.net`, mDNS `phone.local`, or manual tunnel IP).
  - Normalized via `HostHeaders.hostnameOf`, included in `GatePolicy.allowedHosts` and `McpHttpServer.endpointUrls` (and thus selectable in client config snippets and QR codes), and persisted/transferred via `config.json` and `McpSettingsTransfer`.

## 8. Build & Verification Commands

From `.github/workflows/build.yml` and `.github/workflows/markdown.yml`:

```shell
# Unit tests, lint, native alignment, and APKs (requires JDK 21+ & Android SDK 37)
./gradlew :app:assembleDebugUnitTest :app:verifyNativePageAlignment :app:testDebugUnitTest :app:assembleDebugAndroidTest :app:lintDebug --console=plain --stacktrace

# Release APK + CRC32 digest collection (requires signing config)
./gradlew :app:appendDigestToReleasedFiles

# Instrumentation tests (emulator or connected device)
./gradlew :app:connectedDebugAndroidTest --console=plain --stacktrace

# Documentation & localization check
python3 .python/generate_markdown.py --check
```
