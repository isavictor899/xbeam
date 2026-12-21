import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'core/format.dart';
import 'core/native.dart';
import 'core/store.dart';
import 'ui/kit.dart';
import 'ui/nav.dart';
import 'ui/screens/activity.dart';
import 'ui/screens/connect.dart';
import 'ui/screens/files.dart';
import 'ui/screens/home.dart';
import 'ui/screens/library.dart';
import 'ui/screens/send.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  SystemChrome.setSystemUIOverlayStyle(const SystemUiOverlayStyle(
    statusBarColor: Colors.transparent,
    statusBarIconBrightness: Brightness.light,
    systemNavigationBarColor: Colors.black,
  ));
  SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
  Native.init();
  runApp(const XBeamApp());
}

class XBeamApp extends StatelessWidget {
  const XBeamApp({super.key});
  @override
  Widget build(BuildContext context) => MaterialApp(
        title: 'X Beam',
        debugShowCheckedModeBanner: false,
        theme: xbTheme(),
        home: const Shell(),
      );
}

class Shell extends StatefulWidget {
  const Shell({super.key});
  @override
  State<Shell> createState() => _ShellState();
}

class _ShellState extends State<Shell> {
  bool _ready = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _boot();
    Native.events.listen((e) {
      if (e.name == 'route' && e.data is String) {
        final r = e.data as String;
        if (r.startsWith('library')) {
          final kind = Uri.splitQueryString(r.contains('?') ? r.split('?')[1] : '')['kind'];
          Nav.go(XTab.library, kind: kind);
        } else {
          Nav.go(XTab.values.firstWhere((t) => t.name == r, orElse: () => XTab.home));
        }
      }
    });
    Store.i.events.listen((e) {
      final (name, d) = e;
      if (name == 'received') {
        final item = d['item'] as Map?;
        Toasts.show('Received from laptop', body: prettyTitle((item?['name'] ?? '') as String).title, icon: Icons.download_rounded, tint: XB.lime);
        if (mounted) Burst.show(context);
      } else if (name == 'clipboard' && d['from'] == 'laptop') {
        Toasts.show('Copied from your laptop', body: (d['text'] ?? '') as String, icon: Icons.content_paste_rounded);
      } else if (name == 'paired') {
        Toasts.ok('Laptop paired', (d['name'] ?? '') as String);
      }
    });
  }

  Future<void> _boot() async {
    try {
      await Store.i.start();
      if (mounted) setState(() => _ready = true);
      final changed = await Native.call<bool>('requestMedia') ?? false;
      if (changed) Store.i.loadLibrary();
    } catch (e) {
      if (mounted) setState(() => _error = '$e');
    }
  }

  @override
  Widget build(BuildContext context) {
    if (!_ready) {
      return Scaffold(
        body: Center(
          child: _error != null
              ? Padding(padding: const EdgeInsets.all(30), child: Text('X Beam couldn’t start: $_error', style: XB.body, textAlign: TextAlign.center))
              : const _Splash(),
        ),
      );
    }
    return ValueListenableBuilder<XTab>(
      valueListenable: Nav.tab,
      builder: (context, tab, _) => PopScope(
        canPop: tab == XTab.home,
        onPopInvokedWithResult: (didPop, _) {
          if (didPop) return;
          if (tab == XTab.files && FilesScreen.goUp()) return; // up one folder first
          Nav.go(XTab.home);
        },
        child: Scaffold(
          body: Stack(children: [
            IndexedStack(
              index: tab.index,
              children: [
                for (final t in XTab.values)
                  TickerMode(
                    enabled: t == tab,
                    child: switch (t) {
                      XTab.home => const HomeScreen(),
                      XTab.library => const LibraryScreen(),
                      XTab.files => const FilesScreen(),
                      XTab.send => const SendScreen(),
                      XTab.activity => ActivityScreen(visible: tab == XTab.activity),
                      XTab.connect => const ConnectScreen(),
                    },
                  ),
              ],
            ),
            const _TopBar(),
            const _Dock(),
            const ToastHost(),
          ]),
        ),
      ),
    );
  }
}

class _Splash extends StatelessWidget {
  const _Splash();
  @override
  Widget build(BuildContext context) => Column(mainAxisSize: MainAxisSize.min, children: [
        const BrandMark(size: 56),
        const SizedBox(height: 18),
        const Text('X Beam', style: TextStyle(fontSize: 22, fontWeight: FontWeight.w800, letterSpacing: -0.6)),
        const SizedBox(height: 24),
        SizedBox(width: 120, child: LinearProgressIndicator(minHeight: 2, color: XB.lime, backgroundColor: XB.hair)),
      ]);
}

class BrandMark extends StatelessWidget {
  final double size;
  const BrandMark({super.key, this.size = 34});
  @override
  Widget build(BuildContext context) => Container(
        width: size,
        height: size,
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(size * 0.3),
          gradient: const LinearGradient(begin: Alignment.topLeft, end: Alignment.bottomRight, colors: [XB.lime, XB.emerald]),
          boxShadow: const [BoxShadow(color: Color(0x73C8FF00), blurRadius: 22)],
        ),
        child: Icon(Icons.play_arrow_rounded, color: XB.bg1, size: size * 0.7),
      );
}

// ---------------------------------------------------------------- floating top bar

class _TopBar extends StatelessWidget {
  const _TopBar();
  static const _tabs = [
    (XTab.home, 'Home', Icons.home_outlined),
    (XTab.library, 'Library', Icons.grid_view_rounded),
    (XTab.files, 'Files', Icons.folder_outlined),
    (XTab.send, 'Send', Icons.north_rounded),
    (XTab.activity, 'Activity', Icons.show_chart_rounded),
    (XTab.connect, 'Connect', Icons.wifi_tethering),
  ];

  @override
  Widget build(BuildContext context) {
    final top = MediaQuery.paddingOf(context).top;
    return Positioned(
      left: 0,
      right: 0,
      top: 0,
      child: IgnorePointer(
        ignoring: false,
        child: Container(
          padding: EdgeInsets.fromLTRB(14, top + 10, 14, 18),
          decoration: const BoxDecoration(
            gradient: LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, colors: [Color(0xB3000000), Color(0x00000000)]),
          ),
          child: Row(children: [
            const BrandMark(),
            // the pill shrinks to fit narrow phones instead of overflowing
            Expanded(
              child: Center(
                child: FittedBox(
                  fit: BoxFit.scaleDown,
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 8),
                    child: Glass(
                      pill: true,
                      padding: const EdgeInsets.all(4),
                      child: ValueListenableBuilder<XTab>(
                        valueListenable: Nav.tab,
                        builder: (context, cur, _) => Row(mainAxisSize: MainAxisSize.min, children: [
                          for (final (t, label, icon) in _tabs) _TabButton(label: label, icon: icon, active: t == cur, onTap: () => Nav.go(t)),
                        ]),
                      ),
                    ),
                  ),
                ),
              ),
            ),
            ValueListenableBuilder<bool>(
              valueListenable: Store.i.connected,
              builder: (_, up, __) => Container(
                width: 8,
                height: 8,
                margin: const EdgeInsets.only(right: 8),
                decoration: BoxDecoration(
                  color: up ? XB.lime : XB.faint,
                  shape: BoxShape.circle,
                  boxShadow: up ? const [BoxShadow(color: Color(0x99C8FF00), blurRadius: 10)] : null,
                ),
              ),
            ),
            const Avatar('X Beam', size: 34),
          ]),
        ),
      ),
    );
  }
}

class _TabButton extends StatelessWidget {
  final String label;
  final IconData icon;
  final bool active;
  final VoidCallback onTap;
  const _TabButton({required this.label, required this.icon, required this.active, required this.onTap});
  @override
  Widget build(BuildContext context) => GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: () {
          HapticFeedback.selectionClick();
          onTap();
        },
        child: AnimatedContainer(
          duration: XB.med,
          curve: XB.ease,
          height: 40,
          padding: EdgeInsets.symmetric(horizontal: active ? 14 : 11),
          decoration: BoxDecoration(
            color: active ? Colors.white : Colors.transparent,
            borderRadius: BorderRadius.circular(999),
            boxShadow: active ? const [BoxShadow(color: Color(0x59000000), blurRadius: 14, offset: Offset(0, 4))] : null,
          ),
          child: Row(mainAxisSize: MainAxisSize.min, children: [
            Icon(icon, size: 19, color: active ? Colors.black : XB.muted),
            AnimatedSize(
              duration: XB.med,
              curve: XB.ease,
              child: active
                  ? Padding(
                      padding: const EdgeInsets.only(left: 7),
                      child: Text(label, style: const TextStyle(color: Colors.black, fontWeight: FontWeight.w700, fontSize: 14.5, letterSpacing: -0.2)),
                    )
                  : const SizedBox.shrink(),
            ),
          ]),
        ),
      );
}

// ---------------------------------------------------------------- transfer dock

class _Dock extends StatelessWidget {
  const _Dock();
  @override
  Widget build(BuildContext context) {
    final bottom = MediaQuery.paddingOf(context).bottom + 18;
    return Positioned(
      left: 0,
      right: 0,
      bottom: bottom,
      child: ValueListenableBuilder<List<Transfer>>(
        valueListenable: Store.i.transfers,
        builder: (context, items, _) {
          if (items.isEmpty) return const SizedBox.shrink();
          final size = items.fold<int>(0, (s, t) => s + t.size);
          final done = items.fold<int>(0, (s, t) => s + t.done);
          final bps = Store.i.bps.value;
          final label = items.length == 1 ? prettyTitle(items.first.name).title : '${items.length} files';
          final arrow = items.any((t) => t.dir == 'in') ? (items.any((t) => t.dir == 'out') ? '⇅' : '↓') : '↑';
          return Center(
            child: GestureDetector(
              onTap: () => Nav.go(XTab.activity),
              child: Container(
                constraints: BoxConstraints(maxWidth: MediaQuery.sizeOf(context).width - 32),
                padding: const EdgeInsets.fromLTRB(8, 8, 18, 8),
                decoration: BoxDecoration(
                  color: const Color(0xF51A1C17),
                  borderRadius: BorderRadius.circular(999),
                  border: Border.all(color: XB.border),
                  boxShadow: const [BoxShadow(color: Color(0x8C000000), blurRadius: 30, offset: Offset(0, 10))],
                ),
                child: Row(mainAxisSize: MainAxisSize.min, children: [
                  Ring(size > 0 ? done / size : 0, size: 30, label: false),
                  const SizedBox(width: 12),
                  Flexible(child: Text('$arrow $label', maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 14))),
                  const SizedBox(width: 12),
                  Text(fmtSpeed(bps), style: const TextStyle(color: XB.lime, fontWeight: FontWeight.w800, fontSize: 15, fontFeatures: [FontFeature.tabularFigures()])),
                  if (bps > 0) ...[
                    const SizedBox(width: 10),
                    Text(fmtEta((size - done) / bps), style: XB.small),
                  ],
                ]),
              ),
            ),
          );
        },
      ),
    );
  }
}
