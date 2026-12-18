import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;

import 'native.dart';

class MediaItem {
  final String id, name, mime, kind, source, relPath;
  final int size, durationMs, addedAt, width, height;

  MediaItem.fromJson(Map<String, dynamic> j)
      : id = j['id'] as String,
        name = (j['name'] ?? 'file') as String,
        mime = (j['mime'] ?? '') as String,
        kind = (j['kind'] ?? 'file') as String,
        source = (j['source'] ?? 'media') as String,
        relPath = (j['relPath'] ?? '') as String,
        size = (j['size'] as num? ?? 0).toInt(),
        durationMs = (j['durationMs'] as num? ?? 0).toInt(),
        addedAt = (j['addedAt'] as num? ?? 0).toInt(),
        width = (j['width'] as num? ?? 0).toInt(),
        height = (j['height'] as num? ?? 0).toInt();

  bool get isVideo => kind == 'video';
  bool get isImage => kind == 'image';
  bool get isAudio => kind == 'audio';
  bool get inOutbox => source == 'outbox';
}

class Progress {
  final double pos, dur;
  final int at;
  Progress(this.pos, this.dur, this.at);
  double get fraction => dur > 0 ? (pos / dur).clamp(0.0, 1.0) : 0;
}

class Library {
  final List<MediaItem> items;
  final Map<String, MediaItem> byId;
  final Map<String, Progress> progress;
  final Map<String, int> plays;
  final List<String> upNext, received;

  Library(this.items, this.progress, this.plays, this.upNext, this.received) : byId = {for (final i in items) i.id: i};

  factory Library.fromJson(Map<String, dynamic> j) {
    final items = (j['items'] as List? ?? []).map((e) => MediaItem.fromJson(Map<String, dynamic>.from(e as Map))).toList();
    final prog = <String, Progress>{};
    (j['progress'] as Map? ?? {}).forEach((k, v) {
      final m = v as Map;
      prog[k as String] = Progress((m['pos'] as num? ?? 0).toDouble(), (m['dur'] as num? ?? 0).toDouble(), (m['at'] as num? ?? 0).toInt());
    });
    final plays = <String, int>{};
    (j['plays'] as Map? ?? {}).forEach((k, v) => plays[k as String] = (v as num).toInt());
    return Library(items, prog, plays, List<String>.from(j['upNext'] as List? ?? []), List<String>.from(j['received'] as List? ?? []));
  }

  static final empty = Library([], {}, {}, [], []);
}

class Transfer {
  final String id, name, dir, kind;
  final int size, done, bps;
  Transfer.fromJson(Map<String, dynamic> j)
      : id = j['id'] as String,
        name = (j['name'] ?? '') as String,
        dir = (j['dir'] ?? 'in') as String,
        kind = (j['kind'] ?? 'file') as String,
        size = (j['size'] as num? ?? 0).toInt(),
        done = (j['done'] as num? ?? 0).toInt(),
        bps = (j['bps'] as num? ?? 0).toInt();
  double get fraction => size > 0 ? (done / size).clamp(0.0, 1.0) : 0;
}

class ClipEntry {
  final String text, from;
  final int at;
  ClipEntry(this.text, this.from, this.at);
}

class ApiError implements Exception {
  final int status;
  final String message;
  ApiError(this.status, this.message);
  @override
  String toString() => message;
}

/// One place for the server connection and everything the screens show.
/// Separate notifiers so a speed tick doesn't rebuild the library, and vice versa.
class Store {
  Store._();
  static final Store i = Store._();

  String base = '';
  String token = '';
  String deviceName = 'This phone';
  int port = 0;

  final library = ValueNotifier<Library>(Library.empty);
  final transfers = ValueNotifier<List<Transfer>>([]);
  final bps = ValueNotifier<int>(0);
  final graph = ValueNotifier<List<double>>(List.filled(120, 0));
  final connected = ValueNotifier<bool>(false);
  final pin = ValueNotifier<String>('');
  final devices = ValueNotifier<List<Map<String, dynamic>>>([]);
  final clips = ValueNotifier<List<ClipEntry>>([]);
  final lite = ValueNotifier<bool>(true);
  final libraryLoaded = ValueNotifier<bool>(false);

  final _events = StreamController<(String, Map<String, dynamic>)>.broadcast();
  Stream<(String, Map<String, dynamic>)> get events => _events.stream;

  final _client = http.Client();
  Timer? _tick;

  Map<String, String> get headers => {'X-Beam-Token': token};

  String fileUrl(String id) => '$base/api/files/${Uri.encodeComponent(id)}';
  String thumbUrl(String id, int w, int h) => '$base/api/thumb/${Uri.encodeComponent(id)}?w=$w&h=$h';

  /// Waits for the service's server, then authenticates as the phone's owner.
  Future<void> start() async {
    if (Native.isDevice) {
      for (var i = 0; i < 120 && port == 0; i++) {
        port = await Native.call<int>('port') ?? 0;
        if (port == 0) await Future.delayed(const Duration(milliseconds: 50));
      }
      base = 'http://127.0.0.1:$port';
    } else {
      base = Uri.base.origin;
    }
    token = await Native.call<String>('token') ?? '';
    final fx = await Native.call<String>('getPref', {'key': 'fx'});
    lite.value = fx != 'full'; // fast mode unless the user picked full glass
    deviceName = await Native.call<String>('deviceName') ?? deviceName;
    await loadLibrary();
    _connectEvents();
    _tick = Timer.periodic(const Duration(milliseconds: 250), (_) => _idleTick());
    try {
      pin.value = (await get('pin'))['pin'] as String? ?? '';
    } catch (_) {}
  }

  // ---------------------------------------------------------------- http

  Future<dynamic> _send(String method, String path, [Object? body]) async {
    final uri = Uri.parse('$base/api/$path');
    final h = {...headers, if (body != null) 'Content-Type': 'application/json'};
    final b = body == null ? null : jsonEncode(body);
    late http.Response r;
    switch (method) {
      case 'GET':
        r = await _client.get(uri, headers: h);
        break;
      case 'POST':
        r = await _client.post(uri, headers: h, body: b);
        break;
      case 'PUT':
        r = await _client.put(uri, headers: h, body: b);
        break;
      case 'DELETE':
        r = await _client.delete(uri, headers: h);
        break;
    }
    dynamic data;
    try {
      data = r.body.isEmpty ? null : jsonDecode(r.body);
    } catch (_) {}
    if (r.statusCode >= 400) {
      throw ApiError(r.statusCode, (data is Map ? data['error'] as String? : null) ?? 'Request failed (${r.statusCode})');
    }
    return data;
  }

  Future<Map<String, dynamic>> get(String p) async => Map<String, dynamic>.from((await _send('GET', p)) as Map? ?? {});
  Future<dynamic> post(String p, [Object? body]) => _send('POST', p, body ?? {});
  Future<dynamic> put(String p, Object body) => _send('PUT', p, body);
  Future<dynamic> delete(String p) => _send('DELETE', p);

  // ---------------------------------------------------------------- library

  Future<Library> loadLibrary() async {
    try {
      final lib = Library.fromJson(await get('library'));
      library.value = lib;
      libraryLoaded.value = true;
      return lib;
    } catch (_) {
      libraryLoaded.value = true;
      return library.value;
    }
  }

  Timer? _refresh;
  void refreshSoon() {
    _refresh?.cancel();
    _refresh = Timer(const Duration(milliseconds: 350), loadLibrary);
  }

  Future<void> toggleUpNext(MediaItem item) async {
    final on = !library.value.upNext.contains(item.id);
    await post('upnext', {'id': item.id, 'on': on});
    await loadLibrary();
  }

  Future<void> saveProgress(String id, double pos, double dur) async {
    try {
      await put('progress/${Uri.encodeComponent(id)}', {'pos': pos, 'dur': dur});
    } catch (_) {}
  }

  // ---------------------------------------------------------------- live events (SSE)

  Future<void> _connectEvents() async {
    while (true) {
      try {
        final req = http.Request('GET', Uri.parse('$base/api/events'))..headers.addAll(headers);
        final res = await _client.send(req);
        if (res.statusCode != 200) throw Exception('events ${res.statusCode}');
        String? event;
        final data = StringBuffer();
        await for (final line in res.stream.transform(utf8.decoder).transform(const LineSplitter())) {
          if (line.startsWith('event:')) {
            event = line.substring(6).trim();
          } else if (line.startsWith('data:')) {
            data.write(line.substring(5).trim());
          } else if (line.isEmpty) {
            if (event != null && data.isNotEmpty) _onEvent(event, data.toString());
            event = null;
            data.clear();
          }
        }
      } catch (_) {
        // reconnect below
      }
      connected.value = false;
      await Future.delayed(const Duration(milliseconds: 1500));
    }
  }

  void _onEvent(String name, String raw) {
    Map<String, dynamic> d;
    try {
      d = Map<String, dynamic>.from(jsonDecode(raw) as Map);
    } catch (_) {
      return;
    }
    switch (name) {
      case 'hello':
        connected.value = true;
        final g = (d['graph'] as List? ?? []).map((e) => (e as num).toDouble()).toList();
        if (g.isNotEmpty) graph.value = g;
        if (d['pin'] is String) pin.value = d['pin'] as String;
        transfers.value = (d['active'] as List? ?? []).map((e) => Transfer.fromJson(Map<String, dynamic>.from(e as Map))).toList();
        break;
      case 'transfers':
        transfers.value = (d['items'] as List? ?? []).map((e) => Transfer.fromJson(Map<String, dynamic>.from(e as Map))).toList();
        bps.value = (d['bps'] as num? ?? 0).toInt();
        _pushGraph(bps.value.toDouble());
        break;
      case 'pin':
        pin.value = d['pin'] as String? ?? '';
        break;
      case 'devices':
        devices.value = (d['devices'] as List? ?? []).map((e) => Map<String, dynamic>.from(e as Map)).toList();
        break;
      case 'clipboard':
        clips.value = [ClipEntry(d['text'] as String? ?? '', d['from'] as String? ?? 'laptop', (d['at'] as num? ?? 0).toInt()), ...clips.value].take(20).toList();
        break;
      case 'library':
      case 'received':
      case 'upnext':
        refreshSoon();
        break;
    }
    _events.add((name, d));
  }

  void _pushGraph(double v) {
    final g = [...graph.value, v];
    graph.value = g.length > 120 ? g.sublist(g.length - 120) : g;
  }

  void _idleTick() {
    if (transfers.value.isNotEmpty) return;
    if (bps.value != 0) bps.value = 0;
    if (graph.value.every((v) => v == 0)) return; // already flat
    _pushGraph(0);
  }

  Future<void> setFullGlass(bool full) async {
    lite.value = !full;
    await Native.call<bool>('setPref', {'key': 'fx', 'value': full ? 'full' : 'fast'});
  }

  void dispose() => _tick?.cancel();
}
