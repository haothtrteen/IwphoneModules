# 外部动作插件 APK（v1）

参考 `reference_projects/vFlow` 的「外部扩展」模型，做一个**独立 APK** 给 IWPhone
提供额外动作。本轮先落地 **OCR 插件**（ML Kit 离线中英文识别）。

---

## 1. 为什么是独立 APK 而不是塞进主 App

| 维度 | 放进主 App | 独立插件 APK |
|---|---|---|
| 依赖 | ML Kit ~30MB + 传递依赖全进主包 | 只在插件里，主 App 保持**零第三方依赖** |
| 权限 | 相机/存储/无障碍等权限面扩大 | 插件自己声明自己的权限 |
| 稳定性 | 插件崩溃 = 主 App 崩溃 | 独立进程，宿主只通过 Binder 调用 |
| 分发 | 每次更新要重发主 App | 插件可单独安装/卸载 |

宿主绝不会把插件代码加载进自己的进程（不做 DexClassLoader）——隔离靠的是
Android 的独立进程 + Binder，不是安全边界为零的同进程反射。

---

## 2. 协议（v1）

### 2.1 发现

插件 APK 声明一个 Service：

```xml
<service android:name=".PluginProviderService" android:exported="true">
    <intent-filter>
        <action android:name="com.shellmgr.shell_manager.action.PLUGIN_PROVIDER" />
    </intent-filter>
    <meta-data android:name="com.shellmgr.shell_manager.plugin.API_VERSION"
               android:value="1" />
</service>
```

宿主 `queryIntentServices` 扫描（manifest 的 `<queries>` 必须声明该 action，
否则 Android 11+ 包可见性会过滤掉），再 `bindService(BIND_AUTO_CREATE)`。

### 2.2 AIDL

`com.shellmgr.shell_manager.plugin.IPluginProvider`：

```aidl
interface IPluginProvider {
    Bundle getProviderManifest() = 1;
    Bundle executeAction(in Bundle request) = 2;
}
```

### 2.3 清单 JSON

`getProviderManifest()` 返回 `Bundle{ "manifestJson": String }`：

```json
{
  "apiVersion": 1,
  "providerPackage": "com.shellmgr.plugin.ocr",
  "providerName": "IWPhone OCR 插件",
  "providerVersion": "1.0.0",
  "actions": [
    {
      "id": "plugin.ocr.screen",
      "name": "识别屏幕文字(OCR)",
      "description": "截取当前屏幕并用 ML Kit 离线识别文字",
      "category": "OCR 插件",
      "icon": "🔍",
      "params": [
        {"id": "lang", "label": "识别语言", "type": "enum", "options": ["zh","en"], "default": "zh"},
        {"id": "maxLines", "label": "最多返回行数", "type": "number", "default": 60}
      ]
    }
  ]
}
```

`params[].type` 支持 `text` / `number` / `boolean` / `enum`，映射到 Dart 侧的
`ParamType`；`category` 为空时用插件名作为分类。

### 2.4 执行

请求 Bundle：
- `requestId`、`actionId`、`parametersJson`（JSON 对象字符串）、`timeoutMs`

返回 Bundle：
- `ok`（Bool）、`message`（String，展示给用户/日志）、`outputsJson`（String）

## 3. 宿主侧改动（主 App）

| 文件 | 作用 |
|---|---|
| `android/app/src/main/aidl/.../IPluginProvider.aidl` | 协议接口 |
| `plugins/PluginManager.kt` | 发现 / 绑定 / 清单缓存（30s）/ 执行（外层 90s 超时）/ 日志 `IWPhonePlugin` |
| `PluginChannel.kt` | MethodChannel `shellmgr/plugin`：`list` / `refresh` / `providers` / `execute`，全部后台线程 |
| `WorkflowStore.executeStep` | 未知 `moduleId` 的 `else` 分支 → `PluginManager.executeAction` |
| `PluginService`（Dart） | 调通道，把清单转成 `ModuleDef` 填进 `ModuleCatalog` 的 `_external` |
| `ModuleCatalog` | `all` 改为 `_builtin + _external`；`setExternal()` 由 PluginService 调用 |
| `main.dart` / 编辑器 `initState` | 启动时异步加载 + 打开编辑器时刷新（30s 缓存） |

## 4. OCR 插件 APK

工程：`plugin/iwphone-plugin/`（独立 Gradle 项目，AGP 8.11.1 / Kotlin 2.2.20 / Gradle 8.14）

```
plugin/iwphone-plugin/app/src/main/
├── AndroidManifest.xml          # ProviderService + 无障碍服务 + 引导 Activity
├── aidl/.../IPluginProvider.aidl
├── kotlin/com/shellmgr/plugin/ocr/
│   ├── PluginProviderService.kt  # AIDL 实现 + 清单 JSON
│   ├── Actions.kt                # 三个动作
│   ├── OcrEngine.kt              # ML Kit 文本识别（中/英）
│   ├── OcrAccessibilityService.kt# 截图 takeScreenshot + 手势点击 dispatchGesture
│   └── MainActivity.kt           # 开启无障碍引导 + 测试识别
└── res/xml/ocr_accessibility_config.xml  # canTakeScreenshot + canPerformGestures
```

### 4.1 动作

| actionId | 名称 | 参数 | 说明 |
|---|---|---|---|
| `plugin.ocr.screen` | 识别屏幕文字(OCR) | `lang`(zh/en), `maxLines` | 截图 → 离线 OCR → 返回逐行文本（message）+ 坐标 JSON（outputs） |
| `plugin.ocr.find` | 查找屏幕文字 | `text`, `match`(contains/exact/starts_with/regex), `click`, `lang` | 找第一处匹配，`click=true` 时用无障碍手势点击中心 |
| `plugin.ocr.wait` | 等待屏幕文字 | `text`, `match`, `click`, `timeoutMs`, `intervalMs`, `lang` | 轮询 OCR 直到出现，超时报失败 |

### 4.2 截图与点击

- 截图：`AccessibilityService.takeScreenshot()`（Android 11+，无需 MediaProjection 授权弹窗）
- 点击：`AccessibilityService.dispatchGesture()`
- 都在插件自己的无障碍服务里，依赖 `canTakeScreenshot=true` / `canPerformGestures=true`。

### 4.3 依赖

```kotlin
implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
implementation("com.google.mlkit:text-recognition:16.0.1")   // Latin 选项类
```

bundled 模型，离线可用，不依赖 Google Play 服务。APK 约 45MB（模型占大头）。
国内镜像：阿里云 `maven.aliyun.com/repository/google` 实测可达。

## 5. 使用

1. 安装主 App `IWPhone-v1.3.43.apk` 与插件 `IWPhone-OCR-插件.apk`；
2. 打开「IWPhone OCR 插件」→ 打开无障碍设置 → 开启「IWPhone OCR 插件」无障碍服务；
3. 回到 IWPhone → 自动化 → 编辑工作流 → 添加动作，分类「OCR 插件」下能看到三个动作；
4. 首次使用建议在插件里点「测试识别当前屏幕」自检。

## 6. 构建

```bash
# 主 App
cd F:\flutter\shell_manager_app
flutter build apk --release

# 插件 APK
cd plugin\iwphone-plugin
sh gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

`local.properties`（sdk.dir）与 `.gradle/` 已在 .gitignore 忽略。

## 7. 验证结果（2026-12-20 真机 `IFBYCQ89WGS4EIXC`）

| 项 | 结果 |
|---|---|
| 插件安装 | `com.shellmgr.plugin.ocr` 1.0.0 安装成功 |
| 主 App 安装 | v1.3.43+173 安装成功 |
| 服务发现 | `cmd package query-services -a ...PLUGIN_PROVIDER` → 1 services found |
| 宿主发现插件 | logcat：`IWPhonePlugin: discovered providers=1 com.shellmgr.plugin.ocr(3)` |
| 插件进程 | 宿主绑定后插件进程被拉起（PID 17484） |
| 无障碍配置 | aapt2 确认 `canPerformGestures=true` / `canTakeScreenshot=true` |

**未做的验证**：OCR 识别与点击的实际效果需要先手动开启插件无障碍服务，
再在工作流里运行 —— 按用户偏好留给用户在设备上验证（未自动点按 UI）。

## 8. 已知限制 / 后续

- OCR 依赖插件无障碍服务开启；未开时返回明确提示（不静默失败）。
- 插件无障碍服务扫不到节点树（`canRetrieveWindowContent=false`，仅截图+手势）。
- 每轮 `ocr.wait` 都要重新截图 + 识别，间隔过小会耗电/慢；默认 800ms。
- 宿主暂未做插件管理页面（插件列表只在日志与编辑器分类里体现）。
- **AI / MCP** 按本轮范围未做，留待下一轮（MCP 服务 + 工具调用，与插件同目录验）。
