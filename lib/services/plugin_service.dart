import 'dart:convert';

import 'package:flutter/services.dart';

import '../models/workflow.dart';
import 'module_catalog.dart';

/// 外部动作插件（独立 APK）的 Flutter 侧入口。
///
/// 通道 `shellmgr/plugin` 对应 Kotlin 侧 [PluginChannel] / `PluginManager`：
/// 插件 APK 通过 AIDL 提供动作清单，这里把 JSON 映射成 [ModuleDef]，
/// 填进 [ModuleCatalog] 的动态部分，编辑器即可像内置动作一样选到它们。
///
/// 设计取舍：
/// - 加载失败静默：没装插件 / 插件未响应都不能影响内置动作；
/// - 结果缓存 30 秒，编辑器打开时会 [load] 一次（带缓存，不重复绑定）。
class PluginService {
  PluginService._();

  static final PluginService instance = PluginService._();

  static const MethodChannel _channel = MethodChannel('shellmgr/plugin');

  bool _loaded = false;
  bool _loading = false;
  DateTime? _loadedAt;

  /// 已发现插件的摘要：[{package, name, version, apiVersion, actions}]。
  List<Map<String, dynamic>> providers = const [];

  bool get loaded => _loaded;

  /// 加载插件动作（默认 30 秒缓存；[refresh] 强制重新发现）。
  Future<void> load({bool refresh = false}) async {
    if (_loading) return;
    final now = DateTime.now();
    if (!refresh &&
        _loaded &&
        _loadedAt != null &&
        now.difference(_loadedAt!) < const Duration(seconds: 30)) {
      return;
    }
    _loading = true;
    try {
      final raw = await _channel.invokeMethod<String>('list');
      final defs = <ModuleDef>[];
      for (final j in _decode(raw)) {
        final d = _toModuleDef(j);
        if (d != null) defs.add(d);
      }
      ModuleCatalog.setExternal(defs);
      _loaded = true;
      _loadedAt = DateTime.now();

      final rawP = await _channel.invokeMethod<String>('providers');
      providers = _decode(rawP);
    } catch (_) {
      // 通道异常或没有插件：静默，内置动作照常可用
    } finally {
      _loading = false;
    }
  }

  List<Map<String, dynamic>> _decode(String? raw) {
    if (raw == null || raw.isEmpty) return const [];
    try {
      final v = jsonDecode(raw);
      if (v is List) {
        return v
            .whereType<Map>()
            .map((e) => e.cast<String, dynamic>())
            .toList();
      }
    } catch (_) {}
    return const [];
  }

  static ModuleDef? _toModuleDef(Map<String, dynamic> j) {
    final id = (j['id'] as String?)?.trim() ?? '';
    if (id.isEmpty) return null;

    final params = <ParamDef>[];
    final rawParams = j['params'];
    if (rawParams is List) {
      for (final p in rawParams.whereType<Map>()) {
        final m = p.cast<String, dynamic>();
        final pid = (m['id'] as String?)?.trim() ?? '';
        if (pid.isEmpty) continue;
        final type = _paramType(m['type']);
        final options = (m['options'] is List)
            ? (m['options'] as List).map((e) => e.toString()).toList()
            : const <String>[];
        Object? def = m['default'];
        switch (type) {
          case ParamType.number:
            if (def is num) def = def.toInt();
            break;
          case ParamType.boolean:
            def = (def == true || def == 'true');
            break;
          case ParamType.enumValue:
            final s = def?.toString() ?? '';
            def = options.contains(s) ? s : (options.isNotEmpty ? options.first : '');
            break;
          case ParamType.text:
            def = def?.toString() ?? '';
            break;
        }
        params.add(ParamDef(
          id: pid,
          label: (m['label'] as String?)?.trim() ?? pid,
          type: type,
          defaultValue: def,
          options: options,
          hint: (m['hint'] as String?) ?? '',
        ));
      }
    }

    final pluginName = (j['pluginName'] as String?)?.trim() ?? '';
    final cat = (j['category'] as String?)?.trim() ?? '';
    final iconRaw = (j['icon'] as String?)?.trim() ?? '';

    return ModuleDef(
      id: id,
      name: (j['name'] as String?)?.trim() ?? id,
      category: cat.isNotEmpty
          ? cat
          : (pluginName.isNotEmpty ? pluginName : '扩展插件'),
      icon: iconRaw.isNotEmpty ? iconRaw : '🧩',
      params: params,
    );
  }

  static ParamType _paramType(Object? v) {
    switch ((v ?? '').toString().toLowerCase()) {
      case 'number':
      case 'int':
      case 'float':
        return ParamType.number;
      case 'boolean':
      case 'bool':
        return ParamType.boolean;
      case 'enum':
      case 'select':
        return ParamType.enumValue;
      default:
        return ParamType.text;
    }
  }
}
