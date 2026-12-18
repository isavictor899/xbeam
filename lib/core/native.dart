import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

/// Bridge to the Android side (pickers, hotspot, QR, clipboard, permissions).
/// In a web preview build there is no Android, so it answers with harmless stand-ins.
class Native {
  static const _ch = MethodChannel('xbeam/native');
  static final _events = StreamController<NativeEvent>.broadcast();
  static Stream<NativeEvent> get events => _events.stream;

  static bool get isDevice => !kIsWeb;

  static void init() {
    if (!isDevice) return;
    _ch.setMethodCallHandler((call) async {
      if (call.method == 'event') {
        final m = Map<String, dynamic>.from(call.arguments as Map);
        _events.add(NativeEvent(m['name'] as String, m['data']));
      }
      return null;
    });
  }

  static Future<T?> call<T>(String method, [Map<String, dynamic>? args]) async {
    if (!isDevice) return _preview<T>(method, args);
    try {
      return await _ch.invokeMethod<T>(method, args);
    } catch (_) {
      return null;
    }
  }

  static Future<Map<String, dynamic>> callJson(String method, [Map<String, dynamic>? args]) async {
    final r = await call<dynamic>(method, args);
    if (r is String && r.isNotEmpty) {
      try {
        return Map<String, dynamic>.from(jsonDecode(r) as Map);
      } catch (_) {}
    }
    if (r is Map) return Map<String, dynamic>.from(r);
    return {};
  }

  // ---------------------------------------------------------------- web preview stand-ins

  static T? _preview<T>(String method, Map<String, dynamic>? args) {
    Object? v;
    switch (method) {
      case 'port':
        v = 0;
        break;
      case 'token':
        v = Uri.base.queryParameters['owner'] ?? '';
        break;
      case 'deviceName':
        v = 'Met’s Pixel';
        break;
      case 'network':
        v = jsonEncode({
          'addresses': ['192.168.43.1'],
          'wifi': {'connected': false},
          'hotspot': {'active': true, 'ssid': 'XBeam-7F2A', 'password': 'k9m2x7q4', 'band': '5 GHz', 'address': '192.168.43.1'},
        });
        break;
      case 'clipboardText':
        v = 'https://enoralabs.co.ke';
        break;
      case 'pickFiles':
      case 'pickFolder':
        v = {'added': 0};
        break;
      case 'startHotspot':
        v = jsonEncode({'active': true, 'ssid': 'XBeam-7F2A', 'password': 'k9m2x7q4', 'band': '5 GHz'});
        break;
      case 'requestMedia':
        v = false;
        break;
      default:
        v = null;
    }
    return v is T ? v : null;
  }
}

class NativeEvent {
  final String name;
  final dynamic data;
  NativeEvent(this.name, this.data);
}
