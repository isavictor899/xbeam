import 'package:flutter/material.dart';

import '../../core/format.dart';
import '../../core/native.dart';
import '../../core/store.dart';
import '../kit.dart';
import 'activity.dart' show Notice;
import 'player.dart';

/// Files: the phone's whole storage plus installed apps. Anything here can go to the laptop.
class FilesScreen extends StatefulWidget {
  const FilesScreen({super.key});

  static _FilesScreenState? _current;

  /// Android back button: go up a folder first. Returns false at the top.
  static bool goUp() => _current?._goUp() ?? false;

  @override
  State<FilesScreen> createState() => _FilesScreenState();
}

const _ext = {
  'pdf': ('PDF', Icons.picture_as_pdf_outlined, Color(0xFF2EE59D)),
  'doc': ('DOC', Icons.description_outlined, Color(0xFF2EE59D)),
  'docx': ('DOC', Icons.description_outlined, Color(0xFF2EE59D)),
  'txt': ('TXT', Icons.notes_rounded, Color(0xFF2EE59D)),
  'epub': ('EPUB', Icons.menu_book_outlined, Color(0xFF2EE59D)),
  'xls': ('XLS', Icons.grid_on_rounded, Color(0xFF8BE38B)),
  'xlsx': ('XLS', Icons.grid_on_rounded, Color(0xFF8BE38B)),
  'csv': ('CSV', Icons.grid_on_rounded, Color(0xFF8BE38B)),
  'ppt': ('PPT', Icons.slideshow_outlined, Color(0xFFFFC94D)),
  'pptx': ('PPT', Icons.slideshow_outlined, Color(0xFFFFC94D)),
  'zip': ('ZIP', Icons.folder_zip_outlined, Color(0xFFFFC94D)),
  'rar': ('RAR', Icons.folder_zip_outlined, Color(0xFFFFC94D)),
  '7z': ('7Z', Icons.folder_zip_outlined, Color(0xFFFFC94D)),
  'apk': ('APK', Icons.android_rounded, Colors.white),
  'apks': ('APKS', Icons.android_rounded, Colors.white),
};

class _FilesScreenState extends State<FilesScreen> {
  final List<String> _stack = [''];
  bool _apps = false;
  bool _loading = true;
  bool _needsPermission = false;
  String? _error;
  Map<String, dynamic>? _data;
  List<Map<String, dynamic>> _appList = [];
  final Set<String> _sel = {};
  String _q = '';
  late final AppLifecycleListener _life;

  @override
  void initState() {
    super.initState();
    FilesScreen._current = this;
    // coming back from Android's "All files access" screen: try again
    _life = AppLifecycleListener(onResume: () {
      if (_needsPermission) _load();
    });
    _load();
  }

  @override
  void dispose() {
    _life.dispose();
    if (FilesScreen._current == this) FilesScreen._current = null;
    super.dispose();
  }

  Future<void> _load() async {
    setState(() {
      _loading = true;
      _error = null;
      _sel.clear();
    });
    try {
      if (_apps) {
        final r = await Store.i.get('apps');
        _appList = (r['apps'] as List? ?? []).map((e) => Map<String, dynamic>.from(e as Map)).toList();
      } else {
        _data = await Store.i.get('fs?id=${Uri.encodeComponent(_stack.last)}');
      }
      _needsPermission = false;
    } on ApiError catch (e) {
      if (e.status == 403) {
        _needsPermission = true;
      } else {
        _error = e.message;
      }
    } catch (e) {
      _error = '$e';
    }
    if (mounted) setState(() => _loading = false);
  }

  void _open(String id) {
    _stack.add(id);
    _q = '';
    _load();
  }

  void _openCrumb(String id) {
    final i = _stack.indexOf(id);
    if (i >= 0) {
      _stack.removeRange(i + 1, _stack.length);
    } else {
      _stack
        ..clear()
        ..add('')
        ..add(id);
      if (id.isEmpty) _stack.removeLast();
    }
    _load();
  }

  bool _goUp() {
    if (_apps) {
      setState(() => _apps = false);
      _load();
      return true;
    }
    if (_stack.length > 1) {
      _stack.removeLast();
      _load();
      return true;
    }
    return false;
  }

  Future<void> _send(List<String> ids, {String? label}) async {
    if (ids.isEmpty) return;
    try {
      final r = await Store.i.post('outbox/add', {'ids': ids});
      final n = ((r as Map?)?['added'] as num? ?? 0).toInt();
      if (n > 0) {
        Toasts.ok('$n ${n == 1 ? 'file' : 'files'} ready on your laptop', label ?? 'Open Send → Sent from your phone on the laptop.');
        Store.i.loadLibrary();
        setState(() => _sel.clear());
      } else {
        Toasts.show('Already in the outbox', body: label ?? '');
      }
    } catch (e) {
      Toasts.err('Couldn’t send', '$e');
    }
  }

  @override
  Widget build(BuildContext context) {
    final pad = MediaQuery.paddingOf(context);
    final children = <Widget>[];
    final d = _data;
    final atRoot = !_apps && _stack.length == 1;
    final title = _apps ? 'Apps' : (d?['name'] as String? ?? 'Files');
    String? sub;
    if (atRoot && d != null && (d['total'] as num? ?? -1) > 0) {
      sub = '${fmtBytes(d['free'] as num)} free of ${fmtBytes(d['total'] as num)}. Every file type, every folder.';
    }
    if (_apps) sub = 'Send any installed app to your laptop as an APK.';
    children.add(PageHead('Files', title, sub: sub));

    if (_needsPermission) {
      children.add(_permissionCard());
    } else if (_error != null) {
      children.add(Glass(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        const Text('Can’t open this folder', style: XB.h2),
        const SizedBox(height: 8),
        Text(_error!, style: XB.body),
        const SizedBox(height: 12),
        Btn('Back', icon: Icons.arrow_back_rounded, kind: BtnKind.glass, small: true, onTap: _goUp),
      ])));
    } else {
      if (!atRoot) children.add(_crumbs());
      if (atRoot && d != null) children.add(_shortcuts(d));
      if (_apps) {
        children.addAll(_appGrid());
      } else if (d != null) {
        children.add(_filterField());
        if (_sel.isNotEmpty) children.add(_selectionBar());
        children.addAll(_rows(d));
      }
    }
    if (_loading && _data == null && _appList.isEmpty) {
      children.add(const Padding(padding: EdgeInsets.all(30), child: Center(child: SizedBox(width: 28, height: 28, child: CircularProgressIndicator(strokeWidth: 2.5, color: XB.lime)))));
    }

    return RefreshIndicator(
      color: XB.lime,
      backgroundColor: XB.bg1,
      onRefresh: _load,
      child: ListView(
        physics: const BouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
        padding: EdgeInsets.fromLTRB(20, pad.top + 84, 20, 120 + pad.bottom),
        children: children,
      ),
    );
  }

  Widget _permissionCard() => Glass(
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Container(
            width: 60,
            height: 60,
            decoration: BoxDecoration(color: XB.lime, borderRadius: BorderRadius.circular(18)),
            child: const Icon(Icons.folder_open_rounded, size: 30, color: XB.bg1),
          ),
          const SizedBox(height: 16),
          const Text('Allow access to all files', style: XB.h2),
          const SizedBox(height: 8),
          const Text(
              'Android keeps documents, downloads, WhatsApp files and apps private until you allow it once. X Beam only reads files when you or your paired laptop ask for them.',
              style: XB.body),
          const SizedBox(height: 16),
          Btn('Allow access', icon: Icons.lock_open_rounded, kind: BtnKind.lime, onTap: () async {
            final ok = await Native.call<bool>('requestAllFiles');
            if (ok == true || !Native.isDevice) _load();
          }),
          const SizedBox(height: 12),
          const Text('On the next screen, turn on “Allow access to manage all files”, then come back.', style: XB.small),
        ]),
      );

  Widget _crumbs() {
    final crumbs = _apps
        ? [
            {'id': '', 'name': 'Internal storage'},
            {'id': '#apps', 'name': 'Apps'}
          ]
        : List<Map<String, dynamic>>.from((_data?['crumbs'] as List? ?? []).map((e) => Map<String, dynamic>.from(e as Map)));
    return Padding(
      padding: const EdgeInsets.only(bottom: 16),
      child: SingleChildScrollView(
        scrollDirection: Axis.horizontal,
        reverse: true,
        child: Glass(
          pill: true,
          padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
          child: Row(children: [
            for (var i = 0; i < crumbs.length; i++) ...[
              if (i > 0) const Icon(Icons.chevron_right_rounded, size: 16, color: XB.faint),
              GestureDetector(
                onTap: () {
                  final id = crumbs[i]['id'] as String;
                  if (id == '#apps') return;
                  if (_apps) setState(() => _apps = false);
                  _openCrumb(id);
                },
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                  child: Text(crumbs[i]['name'] as String,
                      style: TextStyle(fontWeight: FontWeight.w600, fontSize: 14, color: i == crumbs.length - 1 ? Colors.white : XB.muted)),
                ),
              ),
            ],
          ]),
        ),
      ),
    );
  }

  static const _shortcutIcons = {
    'download': Icons.download_rounded,
    'documents': Icons.description_outlined,
    'camera': Icons.photo_camera_outlined,
    'pictures': Icons.image_outlined,
    'movies': Icons.movie_outlined,
    'music': Icons.music_note_outlined,
    'whatsapp': Icons.chat_outlined,
    'telegram': Icons.send_outlined,
    'sd': Icons.sd_card_outlined,
  };

  Widget _shortcuts(Map<String, dynamic> d) {
    final items = [
      for (final s in (d['shortcuts'] as List? ?? [])) Map<String, dynamic>.from(s as Map),
      {'id': '#apps', 'name': 'Apps', 'icon': 'apps'},
    ];
    return Padding(
      padding: const EdgeInsets.only(bottom: 18),
      child: LayoutBuilder(builder: (context, c) {
        final w = (c.maxWidth - 10) / 2;
        return Wrap(spacing: 10, runSpacing: 10, children: [
          for (final s in items)
            SizedBox(
              width: w,
              child: Pressable(
                onTap: () {
                  if (s['id'] == '#apps') {
                    setState(() => _apps = true);
                    _load();
                  } else {
                    _open(s['id'] as String);
                  }
                },
                child: Glass(
                  radius: 18,
                  padding: const EdgeInsets.all(12),
                  child: Row(children: [
                    Container(
                      width: 38,
                      height: 38,
                      decoration: BoxDecoration(color: const Color(0x24C8FF00), borderRadius: BorderRadius.circular(12)),
                      child: Icon(s['icon'] == 'apps' ? Icons.apps_rounded : _shortcutIcons[s['icon']] ?? Icons.folder_outlined, color: XB.lime, size: 20),
                    ),
                    const SizedBox(width: 10),
                    Expanded(child: Text(s['name'] as String, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 15))),
                  ]),
                ),
              ),
            ),
        ]);
      }),
    );
  }

  Widget _filterField() => Padding(
        padding: const EdgeInsets.only(bottom: 12),
        child: TextField(
          onChanged: (v) => setState(() => _q = v.trim().toLowerCase()),
          decoration: InputDecoration(
            hintText: 'Filter this folder',
            hintStyle: const TextStyle(color: XB.faint),
            prefixIcon: const Icon(Icons.search_rounded, color: XB.muted, size: 20),
            filled: true,
            fillColor: const Color(0x12FFFFFF),
            isDense: true,
            contentPadding: const EdgeInsets.symmetric(vertical: 12),
            border: OutlineInputBorder(borderRadius: BorderRadius.circular(999), borderSide: const BorderSide(color: XB.border)),
            enabledBorder: OutlineInputBorder(borderRadius: BorderRadius.circular(999), borderSide: const BorderSide(color: XB.border)),
            focusedBorder: OutlineInputBorder(borderRadius: BorderRadius.circular(999), borderSide: const BorderSide(color: XB.lime)),
          ),
        ),
      );

  Widget _selectionBar() {
    final entries = {for (final e in (_data?['entries'] as List? ?? [])) (e as Map)['id'] as String: e};
    final bytes = _sel.fold<int>(0, (s, id) => s + ((entries[id]?['size'] as num?) ?? 0).toInt());
    return Padding(
      padding: const EdgeInsets.only(bottom: 12),
      child: Glass(
        pill: true,
        padding: const EdgeInsets.fromLTRB(18, 6, 6, 6),
        child: Row(children: [
          Expanded(child: Text('${_sel.length} selected${bytes > 0 ? ' · ${fmtBytes(bytes)}' : ''}', style: const TextStyle(fontWeight: FontWeight.w700))),
          Btn('Send', icon: Icons.north_rounded, kind: BtnKind.lime, small: true, onTap: () => _send(_sel.toList())),
          const SizedBox(width: 6),
          RoundBtn(Icons.close_rounded, size: 40, onTap: () => setState(_sel.clear)),
        ]),
      ),
    );
  }

  List<Widget> _rows(Map<String, dynamic> d) {
    final all = (d['entries'] as List? ?? []).map((e) => Map<String, dynamic>.from(e as Map)).toList();
    final shown = _q.isEmpty ? all : all.where((e) => (e['name'] as String).toLowerCase().contains(_q)).toList();
    if (shown.isEmpty) {
      return [Padding(padding: const EdgeInsets.all(12), child: Text(all.isEmpty ? 'This folder is empty.' : 'No matches.', style: const TextStyle(color: XB.faint)))];
    }
    return [for (final e in shown.take(1500)) _row(e)];
  }

  Widget _row(Map<String, dynamic> e) {
    final id = e['id'] as String;
    final isDir = e['dir'] == true;
    final name = e['name'] as String;
    final kind = (e['kind'] ?? 'file') as String;
    final selected = _sel.contains(id);
    final ext = name.contains('.') ? name.split('.').last.toLowerCase() : '';
    final spec = _ext[ext];
    final color = isDir ? XB.lime : spec?.$3 ?? (['video', 'image', 'audio'].contains(kind) ? XB.lime : XB.muted);
    final iconData = isDir ? Icons.folder_rounded : spec?.$2 ?? kindIcon(kind);
    final box = Container(
      width: 46,
      height: 46,
      decoration: BoxDecoration(color: color.withAlpha(36), borderRadius: BorderRadius.circular(12)),
      child: Stack(alignment: Alignment.center, children: [
        Icon(iconData, color: color, size: 22),
        if (spec != null)
          Positioned(
            bottom: 3,
            child: Container(
              padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 1),
              decoration: BoxDecoration(color: const Color(0x8C000000), borderRadius: BorderRadius.circular(4)),
              child: Text(spec.$1, style: const TextStyle(fontSize: 8, fontWeight: FontWeight.w800)),
            ),
          ),
      ]),
    );
    final thumb = !isDir && (kind == 'image' || kind == 'video');
    final meta = isDir
        ? '${(e['count'] as num? ?? -1) >= 0 ? '${e['count']} item${e['count'] == 1 ? '' : 's'}' : 'Folder'}'
        : '${fmtBytes(e['size'] as num? ?? 0)} · ${fmtAgo((e['addedAt'] as num? ?? 0).toInt())}';

    void toggle() => setState(() => selected ? _sel.remove(id) : _sel.add(id));

    return Padding(
      padding: const EdgeInsets.only(bottom: 8),
      child: Pressable(
        scale: 0.98,
        onTap: () {
          if (_sel.isNotEmpty) return toggle();
          if (isDir) return _open(id);
          if (kind == 'video' || kind == 'audio' || kind == 'image') {
            openItem(context, MediaItem.fromJson(e));
          } else {
            toggle(); // documents, archives, APKs: tap to select, then Send
          }
        },
        child: GestureDetector(
          onLongPress: toggle,
          child: AnimatedContainer(
            duration: XB.fast,
            padding: const EdgeInsets.fromLTRB(10, 9, 4, 9),
            decoration: BoxDecoration(
              color: selected ? const Color(0x14C8FF00) : const Color(0x09FFFFFF),
              borderRadius: BorderRadius.circular(14),
              border: Border.all(color: selected ? const Color(0x8CC8FF00) : XB.hair),
            ),
            child: Row(children: [
              if (_sel.isNotEmpty) ...[
                Icon(selected ? Icons.check_circle_rounded : Icons.radio_button_unchecked_rounded, color: selected ? XB.lime : XB.faint, size: 22),
                const SizedBox(width: 8),
              ],
              thumb
                  ? ClipRRect(borderRadius: BorderRadius.circular(12), child: SizedBox(width: 46, height: 46, child: NetThumb(id: id, w: 120, h: 120, displayWidth: 46, fallback: box)))
                  : box,
              const SizedBox(width: 12),
              Expanded(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text(name, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 14.5)),
                  const SizedBox(height: 3),
                  Text(meta, style: XB.small),
                ]),
              ),
              IconButton(
                tooltip: 'Send to laptop',
                icon: const Icon(Icons.north_rounded, color: XB.lime),
                onPressed: () => _send([id], label: name),
              ),
            ]),
          ),
        ),
      ),
    );
  }

  List<Widget> _appGrid() {
    if (_appList.isEmpty && !_loading) {
      return [const Padding(padding: EdgeInsets.all(12), child: Text('No apps to show.', style: TextStyle(color: XB.faint)))];
    }
    return [
      const Padding(
          padding: EdgeInsets.only(bottom: 12),
          child: Notice('Apps split into several parts arrive on the laptop as a folder of APKs. Install those with an app like SAI.', good: true),
        ),
      LayoutBuilder(builder: (context, c) {
        const gap = 10.0;
        final w = (c.maxWidth - gap * 2) / 3;
        return Wrap(spacing: gap, runSpacing: gap, children: [
          for (final a in _appList)
            SizedBox(
              width: w,
              child: Pressable(
                onTap: () => _send([a['id'] as String], label: a['name'] as String),
                child: Glass(
                  radius: 18,
                  padding: const EdgeInsets.all(12),
                  child: Column(children: [
                    ClipRRect(
                      borderRadius: BorderRadius.circular(14),
                      child: Image.network(
                        '${Store.i.base}/api/appicon/${Uri.encodeComponent(a['pkg'] as String)}',
                        headers: Store.i.headers,
                        width: 52,
                        height: 52,
                        cacheWidth: 144,
                        errorBuilder: (_, __, ___) => Container(
                          width: 52,
                          height: 52,
                          color: const Color(0x24C8FF00),
                          alignment: Alignment.center,
                          child: Text((a['name'] as String).isNotEmpty ? (a['name'] as String)[0] : '?',
                              style: const TextStyle(color: XB.lime, fontWeight: FontWeight.w800, fontSize: 20)),
                        ),
                      ),
                    ),
                    const SizedBox(height: 8),
                    Text(a['name'] as String, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 13)),
                    Text(fmtBytes(a['size'] as num? ?? 0), style: const TextStyle(color: XB.muted, fontSize: 11.5)),
                  ]),
                ),
              ),
            ),
        ]);
      }),
      const SizedBox(height: 10),
      const Text('Tap an app to send it to your laptop.', style: XB.small),
    ];
  }
}
