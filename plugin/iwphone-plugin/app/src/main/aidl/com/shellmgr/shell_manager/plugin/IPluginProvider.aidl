// IWPhone 外部动作插件协议（宿主 ↔ 插件 APK）。
//
// 参考 vFlow 的 IVFlowExtensionProvider 思路（独立 APK 声明 Service、AIDL 绑定、
// 清单 JSON 描述可提供的动作），但命名空间与字段是我们自己的，不依赖 vFlow。
//
// 协议版本 1：
//   getProviderManifest() -> Bundle{ "manifestJson": String }   ← ProviderManifest JSON
//   executeAction(Bundle) -> Bundle{ "ok": Boolean, "message": String, "outputsJson": String }
//
// 请求 Bundle 键：
//   "requestId"       String
//   "actionId"        String
//   "parametersJson"  String（JSON 对象）
//   "timeoutMs"       Long
package com.shellmgr.shell_manager.plugin;

import android.os.Bundle;

interface IPluginProvider {
    Bundle getProviderManifest() = 1;
    Bundle executeAction(in Bundle request) = 2;
}
