import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../../core/format.dart';
import '../../core/native.dart';
import '../../core/store.dart';
import '../kit.dart';
import 'send.dart';

class ActivityScreen extends StatefulWidget {
  final bool visible;
  const ActivityScreen({super.key, this.visible = false});
  @override
  State<ActivityScreen> createState() => _ActivityScreenState();
}

class _ActivityScreenState extends State<ActivityScreen> {
  Map<String, dynamic>? _stats;
  Map<String, dynamic> _net = {};
  StreamSubscription? _sub;
  double _peak = 0;

  @override
  void initState() {
    super.initState();
    _load();
    _sub = Store.i.events.listen((e) {
      if (e.$1 == 'finished') Future.delayed(const Duration(milliseconds: 300), _load);
    });
  }

  @override
  void didUpdateWidget(ActivityScreen old) {
    super.didUpdateWidget(old);
    if (widget.visible && !old.visible) _load();
  }

  Future<void> _load() async {
    try {
      final s = await Store.i.get('stats');
      final n = await Native.callJson('network');
      if (mounted) setState(() {
        _stats = s;
        _net = n;
      });
    } catch (_) {}
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final pad = MediaQuery.paddingOf(context);
    final s = _stats;
    return ListView(
      physics: const BouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
      padding: EdgeInsets.fromLTRB(20, pad.top + 84, 20, 120 + pad.bottom),
      children: [
        const PageHead('Activity', 'Transfers'),
        Glass(
          padding: const EdgeInsets.fromLTRB(20, 20, 20, 14),
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            const Eyebrow('Right now'),
            const SizedBox(height: 10),
            ValueListenableBuilder<int>(
              valueListenable: Store.i.bps,
              builder: (_, bps, __) {
                _peak = math.max(_peak, bps.toDouble());
                final p = speedParts(bps);
                return Row(crossAxisAlignment: CrossAxisAlignment.end, children: [
                  Text(p[0], style: const TextStyle(fontSize: 64, fontWeight: FontWeight.w800, letterSpacing: -3.5, height: 0.95, fontFeatures: [FontFeature.tabularFigures()])),
                  const SizedBox(width: 8),
                  Padding(padding: const EdgeInsets.only(bottom: 8), child: Text(p[1], style: const TextStyle(fontSize: 20, color: XB.muted, fontWeight: FontWeight.w600))),
                  const Spacer(),
                  Padding(
                    padding: const EdgeInsets.only(bottom: 8),
                    child: Column(crossAxisAlignment: CrossAxisAlignment.end, children: [
                      const Text('Session peak', style: XB.small),
                      Text(_peak > 0 ? fmtSpeed(_peak) : '–', style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 16)),
                    ]),
                  ),
                ]);
              },
            ),
            const SizedBox(height: 12),
            SizedBox(
              height: 190,
              child: RepaintBoundary(
                child: ValueListenableBuilder<List<double>>(
                  valueListenable: Store.i.graph,
                  builder: (_, g, __) => CustomPaint(painter: SpeedGraphPainter(g), size: Size.infinite),
                ),
              ),
            ),
            const SizedBox(height: 8),
            ValueListenableBuilder<List<Transfer>>(
              valueListenable: Store.i.transfers,
              builder: (_, items, __) => items.isEmpty
                  ? const Padding(padding: EdgeInsets.symmetric(vertical: 8), child: Text('Nothing moving right now.', style: TextStyle(color: XB.faint)))
                  : Column(children: [
                      for (final t in items)
                        InfoRow(
                          icon: Icons.swap_vert_rounded,
                          leading: Ring(t.fraction),
                          title: '${t.dir == 'in' ? '↓ From laptop' : '↑ To laptop'} · ${prettyTitle(t.name).title}',
                          sub: '${fmtBytes(t.done)} of ${fmtBytes(t.size)} · ${fmtSpeed(t.bps)}${t.bps > 0 ? ' · ${fmtEta((t.size - t.done) / t.bps)}' : ''}',
                        ),
                    ]),
            ),
          ]),
        ),
        const SizedBox(height: 16),
        if (s != null)
          GridView.count(
            crossAxisCount: 2,
            shrinkWrap: true,
            physics: const NeverScrollableScrollPhysics(),
            mainAxisSpacing: 12,
            crossAxisSpacing: 12,
            childAspectRatio: 1.35,
            children: [
              _Stat('01', fmtBytes((s['totalIn'] as num? ?? 0) + (s['totalOut'] as num? ?? 0)), 'Moved in total'),
              _Stat('02', (s['fastestBps'] as num? ?? 0) > 0 ? fmtSpeed(s['fastestBps'] as num) : '–', 'Fastest transfer'),
              _Stat('03', '${s['transfers'] ?? 0}', 'Files beamed'),
              _Stat('04', '${fmtBytes(s['totalIn'] as num? ?? 0, 0)} / ${fmtBytes(s['totalOut'] as num? ?? 0, 0)}', 'In / out'),
            ],
          ),
        const SizedBox(height: 16),
        _networkCard(),
        const SizedBox(height: 16),
        Glass(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            const Text('History', style: XB.h2),
            const SizedBox(height: 12),
            if (s == null || (s['history'] as List? ?? []).isEmpty)
              const Text('Your transfers will be listed here.', style: TextStyle(color: XB.faint))
            else
              for (final h in (s['history'] as List).take(40))
                InfoRow(
                  icon: kindIcon((h['kind'] ?? 'file') as String),
                  title: prettyTitle((h['name'] ?? '') as String).title,
                  sub: '${h['dir'] == 'in' ? 'Laptop → phone' : 'Phone → laptop'} · ${fmtBytes(h['size'] as num? ?? 0)} · ${fmtSpeed(h['bps'] as num? ?? 0)} · ${fmtAgo((h['at'] as num? ?? 0).toInt())}',
                ),
          ]),
        ),
      ],
    );
  }

  Widget _networkCard() {
    final hs = Map<String, dynamic>.from(_net['hotspot'] as Map? ?? {});
    final wifi = Map<String, dynamic>.from(_net['wifi'] as Map? ?? {});
    final band = hs['active'] == true ? hs['band'] as String? : wifi['band'] as String?;
    final via = hs['active'] == true ? 'Phone hotspot' : wifi['connected'] == true ? 'Wi-Fi' : 'Not on Wi-Fi';
    Widget? note;
    if (band == '2.4 GHz') {
      note = const Notice('You’re on 2.4 GHz, which tops out around 5–10 MB/s. Set your hotspot (Settings → Hotspot → AP band) or router to 5 GHz for 3–6× faster transfers.');
    } else if (band != null && band != 'unknown' && band != 'Wi-Fi') {
      note = Notice('$band link. You’re set up for full speed.', good: true);
    } else if (wifi['connected'] != true && hs['active'] != true) {
      note = const Notice('Connect to Wi-Fi or start the X Beam hotspot on the Connect tab so the laptop can reach this phone.');
    }
    return Glass(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        const Text('Network', style: XB.h2),
        const SizedBox(height: 12),
        _kv('Connection', via),
        _kv('Band', band ?? '–'),
        if (wifi['linkMbps'] != null) _kv('Link rate', '${wifi['linkMbps']} Mbps'),
        if (note != null) ...[const SizedBox(height: 12), note],
      ]),
    );
  }

  Widget _kv(String k, String v) => Padding(
        padding: const EdgeInsets.only(bottom: 6),
        child: Row(children: [SizedBox(width: 110, child: Text(k, style: const TextStyle(color: XB.muted))), Expanded(child: Text(v, style: const TextStyle(fontWeight: FontWeight.w600)))]),
      );
}

class _Stat extends StatelessWidget {
  final String n, v, l;
  const _Stat(this.n, this.v, this.l);
  @override
  Widget build(BuildContext context) => Glass(
        padding: const EdgeInsets.all(16),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text(n, style: const TextStyle(color: XB.lime, fontSize: 11, fontWeight: FontWeight.w800, letterSpacing: 1.6)),
          const Spacer(),
          FittedBox(
            fit: BoxFit.scaleDown,
            alignment: Alignment.centerLeft,
            child: Text(v, style: const TextStyle(fontSize: 26, fontWeight: FontWeight.w800, letterSpacing: -1.2)),
          ),
          const SizedBox(height: 4),
          Text(l, style: XB.small),
        ]),
      );
}

class Notice extends StatelessWidget {
  final String text;
  final bool good;
  const Notice(this.text, {super.key, this.good = false});
  @override
  Widget build(BuildContext context) => Container(
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(
          color: good ? const Color(0x14C8FF00) : const Color(0x1AFFC94D),
          borderRadius: BorderRadius.circular(14),
          border: Border.all(color: good ? const Color(0x4DC8FF00) : const Color(0x4DFFC94D)),
        ),
        child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Icon(good ? Icons.check_circle_outline : Icons.warning_amber_rounded, size: 20, color: good ? XB.lime : XB.amber),
          const SizedBox(width: 10),
          Expanded(child: Text(text, style: TextStyle(color: good ? const Color(0xFFEAFFB0) : const Color(0xFFFFE2A3), height: 1.45, fontSize: 14))),
        ]),
      );
}

/// Smooth lime line with a soft fill. Repaints only when new speed samples arrive.
class SpeedGraphPainter extends CustomPainter {
  final List<double> data;
  SpeedGraphPainter(this.data);

  static double _nice(double v) {
    const mb = 1024 * 1024.0;
    for (final s in [1, 2, 5, 10, 20, 30, 50, 80, 100, 150, 200, 300, 500, 1000]) {
      if (s * mb >= v) return s * mb;
    }
    return v;
  }

  @override
  void paint(Canvas canvas, Size size) {
    const right = 62.0, bottom = 20.0, top = 8.0;
    final gw = size.width - right, gh = size.height - top - bottom;
    final peak = _nice(math.max(1024 * 1024, data.fold<double>(0, (a, b) => math.max(a, b))) * 1.15);
    final grid = Paint()..color = const Color(0x12FFFFFF);
    for (var i = 0; i <= 3; i++) {
      final y = top + gh - gh * i / 3;
      canvas.drawLine(Offset(0, y), Offset(gw, y), grid);
      _text(canvas, fmtSpeed(peak * i / 3), Offset(gw + 8, y - 7), 10.5);
    }
    _text(canvas, '30s ago', Offset(0, size.height - 14), 10.5);
    _text(canvas, 'now', Offset(gw - 22, size.height - 14), 10.5);
    if (data.length < 2) return;
    final pts = [
      for (var i = 0; i < data.length; i++) Offset(gw * i / (data.length - 1), top + gh - (data[i] / peak).clamp(0.0, 1.0) * gh),
    ];
    final path = Path()..moveTo(pts.first.dx, pts.first.dy);
    for (var i = 1; i < pts.length; i++) {
      final a = pts[i - 1], b = pts[i];
      final mx = (a.dx + b.dx) / 2;
      path.cubicTo(mx, a.dy, mx, b.dy, b.dx, b.dy);
    }
    final fill = Path.from(path)
      ..lineTo(pts.last.dx, top + gh)
      ..lineTo(pts.first.dx, top + gh)
      ..close();
    canvas.drawPath(
      fill,
      Paint()
        ..shader = const LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, colors: [Color(0x52C8FF00), Color(0x002EE59D)])
            .createShader(Rect.fromLTWH(0, top, gw, gh)),
    );
    canvas.drawPath(path, Paint()
      ..color = XB.lime
      ..style = PaintingStyle.stroke
      ..strokeWidth = 2.5
      ..strokeJoin = StrokeJoin.round);
    canvas.drawCircle(pts.last, 9, Paint()..color = const Color(0x40C8FF00));
    canvas.drawCircle(pts.last, 4, Paint()..color = Colors.white);
  }

  void _text(Canvas c, String s, Offset o, double size) {
    final tp = TextPainter(
      text: TextSpan(text: s, style: TextStyle(fontFamily: 'Inter', fontSize: size, fontWeight: FontWeight.w600, color: const Color(0x66FFFFFF))),
      textDirection: TextDirection.ltr,
    )..layout();
    tp.paint(c, o);
  }

  @override
  bool shouldRepaint(SpeedGraphPainter old) => !identical(old.data, data);
}
