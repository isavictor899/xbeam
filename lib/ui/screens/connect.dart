import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';

import 'package:flutter/material.dart';

import '../../core/format.dart';
import '../../core/native.dart';
import '../../core/store.dart';
import '../kit.dart';
import 'activity.dart' show Notice;
import 'library.dart' show Segmented;

class ConnectScreen extends StatefulWidget {
  const ConnectScreen({super.key});
  @override
  State<ConnectScreen> createState() => _ConnectScreenState();
}

class _ConnectScreenState extends State<ConnectScreen> {
  Map<String, dynamic> _net = {};
  Uint8List? _qr, _wifiQr;
  String _qrFor = '', _wifiQrFor = '';
  bool _starting = false;
  String? _hotspotError;
  StreamSubscription? _nativeSub;

  @override
  void initState() {
    super.initState();
    _refresh();
    _loadDevices();
    _nativeSub = Native.events.listen((e) {
      if (e.name == 'network') _refresh();
    });
    Store.i.pin.addListener(_refresh);
  }

  @override
  void dispose() {
    _nativeSub?.cancel();
    Store.i.pin.removeListener(_refresh);
    super.dispose();
  }

  Map<String, dynamic> get _hotspot => Map<String, dynamic>.from(_net['hotspot'] as Map? ?? {});
  Map<String, dynamic> get _wifi => Map<String, dynamic>.from(_net['wifi'] as Map? ?? {});

  String? get _url {
    final ips = List<String>.from(_net['addresses'] as List? ?? []);
    final best = (_hotspot['active'] == true ? _hotspot['address'] as String? : null) ?? (ips.isNotEmpty ? ips.first : null);
    final port = Store.i.port == 0 ? 8080 : Store.i.port;
    return best == null ? null : 'http://$best:$port';
  }

  Future<void> _refresh() async {
    final n = await Native.callJson('network');
    if (!mounted) return;
    setState(() => _net = n);
    final url = _url;
    if (url != null) {
      final text = '$url/#pin=${Store.i.pin.value}';
      if (text != _qrFor) {
        _qrFor = text;
        final b = await Native.call<Uint8List>('qr', {'text': text, 'size': 420});
        if (mounted) setState(() => _qr = b);
      }
    }
    final hs = _hotspot;
    if (hs['active'] == true) {
      final esc = (Object? s) => '${s ?? ''}'.replaceAllMapped(RegExp(r'([\\;,:"])'), (m) => '\\${m[1]}');
      final text = 'WIFI:T:WPA;S:${esc(hs['ssid'])};P:${esc(hs['password'])};;';
      if (text != _wifiQrFor) {
        _wifiQrFor = text;
        final b = await Native.call<Uint8List>('qr', {'text': text, 'size': 360});
        if (mounted) setState(() => _wifiQr = b);
      }
    }
  }

  Future<void> _loadDevices() async {
    try {
      final d = await Store.i.get('devices');
      Store.i.devices.value = (d['devices'] as List? ?? []).map((e) => Map<String, dynamic>.from(e as Map)).toList();
    } catch (_) {}
  }

  Future<void> _startHotspot() async {
    setState(() {
      _starting = true;
      _hotspotError = null;
    });
    final r = await Native.call<String>('startHotspot');
    Map<String, dynamic> m = {};
    try {
      m = Map<String, dynamic>.from(jsonDecode(r ?? '{}') as Map);
    } catch (_) {}
    if (!mounted) return;
    setState(() {
      _starting = false;
      if (m['active'] != true) _hotspotError = (m['error'] as String?) ?? 'The phone didn’t answer. Try again.';
    });
    if (m['active'] == true) Toasts.ok('Hotspot on', 'Join “${m['ssid']}” from your laptop');
    _refresh();
  }

  @override
  Widget build(BuildContext context) {
    final pad = MediaQuery.paddingOf(context);
    return ListView(
      physics: const BouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
      padding: EdgeInsets.fromLTRB(20, pad.top + 84, 20, 120 + pad.bottom),
      children: [
        const PageHead('Connect', 'Connect a laptop'),
        _addressCard(),
        const SizedBox(height: 16),
        _hotspotCard(),
        const SizedBox(height: 16),
        Glass(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Row(children: [
              const Expanded(child: Text('Pairing PIN', style: XB.h2)),
              IconButton(
                icon: const Icon(Icons.refresh_rounded, color: XB.muted),
                onPressed: () async {
                  try {
                    Store.i.pin.value = ((await Store.i.post('pin')) as Map)['pin'] as String;
                  } catch (_) {}
                },
              ),
            ]),
            const SizedBox(height: 10),
            ValueListenableBuilder<String>(
              valueListenable: Store.i.pin,
              builder: (_, pin, __) => Row(children: [
                for (final d in (pin.isEmpty ? '------' : pin).split(''))
                  Expanded(
                    child: Container(
                      height: 62,
                      margin: const EdgeInsets.only(right: 7),
                      alignment: Alignment.center,
                      decoration: BoxDecoration(color: const Color(0x12FFFFFF), borderRadius: BorderRadius.circular(14), border: Border.all(color: XB.border)),
                      child: Text(d, style: const TextStyle(fontSize: 30, fontWeight: FontWeight.w800)),
                    ),
                  ),
              ]),
            ),
            const SizedBox(height: 12),
            const Text('A laptop needs this once. After that it’s trusted until you remove it below. The PIN changes after every pairing.', style: XB.small),
          ]),
        ),
        const SizedBox(height: 16),
        Glass(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            const Text('Trusted laptops', style: XB.h2),
            const SizedBox(height: 12),
            ValueListenableBuilder<List<Map<String, dynamic>>>(
              valueListenable: Store.i.devices,
              builder: (_, devs, __) => devs.isEmpty
                  ? const Text('None yet.', style: TextStyle(color: XB.faint))
                  : Column(children: [
                      for (final d in devs)
                        Padding(
                          padding: const EdgeInsets.only(bottom: 8),
                          child: Row(children: [
                            Avatar((d['name'] ?? 'Laptop') as String, size: 40),
                            const SizedBox(width: 12),
                            Expanded(
                              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                                Text((d['name'] ?? 'Laptop') as String, style: const TextStyle(fontWeight: FontWeight.w600)),
                                Text('Paired ${fmtAgo((d['addedAt'] as num? ?? 0).toInt())} · seen ${fmtAgo((d['lastSeen'] as num? ?? 0).toInt())}', style: XB.small),
                              ]),
                            ),
                            IconButton(
                              icon: const Icon(Icons.delete_outline_rounded, color: XB.muted),
                              onPressed: () async {
                                try {
                                  await Store.i.delete('devices/${d['id']}');
                                  Toasts.show('Removed', body: '${d['name']} needs the PIN again to connect.');
                                } catch (_) {}
                                _loadDevices();
                              },
                            ),
                          ]),
                        ),
                    ]),
            ),
          ]),
        ),
        const SizedBox(height: 16),
        Glass(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            const Text('Look & speed', style: XB.h2),
            const SizedBox(height: 12),
            ValueListenableBuilder<bool>(
              valueListenable: Store.i.lite,
              builder: (_, lite, __) => Segmented(
                options: const [('fast', 'Fast'), ('full', 'Full glass')],
                value: lite ? 'fast' : 'full',
                onChanged: (v) => Store.i.setFullGlass(v == 'full'),
              ),
            ),
            const SizedBox(height: 12),
            const Text('Fast keeps the look but skips live background blur. Full glass blurs what’s behind the bars and panels; it looks best on flagship phones.', style: XB.small),
          ]),
        ),
        const SizedBox(height: 16),
        Glass(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            const Text('X Beam service', style: XB.h2),
            const SizedBox(height: 10),
            const Text('X Beam keeps running in the background with a notification while it’s sharing. Stop it when you’re done to save battery.', style: XB.small),
            const SizedBox(height: 14),
            Btn('Stop sharing', icon: Icons.stop_rounded, kind: BtnKind.danger, small: true, onTap: () => Native.call<bool>('stopServer')),
          ]),
        ),
      ],
    );
  }

  Widget _addressCard() {
    final url = _url;
    if (url == null) {
      return const Glass(
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('Not on a network yet', style: XB.h2),
          SizedBox(height: 12),
          Notice('Join a Wi-Fi network, or start the X Beam hotspot below, so your laptop can reach this phone.'),
        ]),
      );
    }
    final hs = _hotspot;
    final wifiName = _wifi['ssid'] as String?;
    final ips = List<String>.from(_net['addresses'] as List? ?? []);
    return Glass(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(crossAxisAlignment: CrossAxisAlignment.center, children: [
          Container(
            width: 150,
            height: 150,
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(color: Colors.white, borderRadius: BorderRadius.circular(20), boxShadow: const [BoxShadow(color: Color(0x2EC8FF00), blurRadius: 50)]),
            child: _qr == null ? const SizedBox() : Image.memory(_qr!, filterQuality: FilterQuality.none, gaplessPlayback: true),
          ),
          const SizedBox(width: 18),
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Eyebrow('Ready', lead: Container(width: 9, height: 9, decoration: const BoxDecoration(color: XB.lime, shape: BoxShape.circle, boxShadow: [BoxShadow(color: Color(0x99C8FF00), blurRadius: 10)]))),
              const SizedBox(height: 10),
              const Text('On your laptop, open', style: XB.small),
              const SizedBox(height: 4),
              FittedBox(
                fit: BoxFit.scaleDown,
                alignment: Alignment.centerLeft,
                child: Text(url.replaceFirst('http://', ''), style: const TextStyle(fontSize: 24, fontWeight: FontWeight.w800, letterSpacing: -0.8)),
              ),
            ]),
          ),
        ]),
        if (ips.length > 1) ...[
          const SizedBox(height: 10),
          Text('Also: ${ips.where((x) => !url.contains(x)).join(', ')}', style: const TextStyle(color: XB.faint, fontSize: 12.5)),
        ],
        const SizedBox(height: 16),
        _step(1, hs['active'] == true ? 'Put the laptop on the ${hs['ssid'] ?? 'X Beam'} hotspot.' : wifiName != null ? 'Put the laptop on $wifiName.' : 'Put the laptop on the same Wi-Fi.'),
        _step(2, 'Open the address above in a browser, or scan the code with the laptop’s camera.'),
        _step(3, 'Enter the PIN shown below.'),
      ]),
    );
  }

  Widget _step(int n, String text) => Padding(
        padding: const EdgeInsets.only(bottom: 6),
        child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
          SizedBox(width: 22, child: Text('$n.', style: const TextStyle(color: XB.lime, fontWeight: FontWeight.w800))),
          Expanded(child: Text(text, style: const TextStyle(color: XB.muted, height: 1.4))),
        ]),
      );

  Widget _hotspotCard() {
    final hs = _hotspot;
    if (hs['active'] == true) {
      return Glass(
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            const Expanded(child: Text('X Beam hotspot is on', style: XB.h2)),
            Pill((hs['band'] ?? 'Wi-Fi') as String, lime: true),
          ]),
          const SizedBox(height: 14),
          Row(children: [
            Container(
              width: 120,
              height: 120,
              padding: const EdgeInsets.all(9),
              decoration: BoxDecoration(color: Colors.white, borderRadius: BorderRadius.circular(16)),
              child: _wifiQr == null ? const SizedBox() : Image.memory(_wifiQr!, filterQuality: FilterQuality.none, gaplessPlayback: true),
            ),
            const SizedBox(width: 16),
            Expanded(
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                const Text('Network', style: XB.small),
                Text('${hs['ssid'] ?? ''}', style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 16)),
                const SizedBox(height: 8),
                const Text('Password', style: XB.small),
                SelectableText('${hs['password'] ?? ''}', style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 16)),
                const SizedBox(height: 8),
                const Text('Internet not shared. Files only.', style: XB.small),
              ]),
            ),
          ]),
          if (hs['band'] == '2.4 GHz') ...[
            const SizedBox(height: 14),
            const Notice('This phone opened the hotspot on 2.4 GHz. For top speed, use your normal hotspot set to 5 GHz in Settings, or a 5 GHz router.'),
          ],
          const SizedBox(height: 14),
          Btn('Turn off', icon: Icons.close_rounded, kind: BtnKind.glass, small: true, onTap: () async {
            await Native.call<bool>('stopHotspot');
            Future.delayed(const Duration(milliseconds: 300), _refresh);
          }),
        ]),
      );
    }
    return Glass(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        const Text('No Wi-Fi? Make one.', style: XB.h2),
        const SizedBox(height: 8),
        const Text('X Beam can open a private hotspot just for this transfer. The laptop joins it and files go directly phone ⇄ laptop. No router hop and no mobile data.', style: XB.body),
        const SizedBox(height: 14),
        Btn(_starting ? 'Starting…' : 'Start X Beam hotspot', icon: Icons.wifi_tethering, kind: BtnKind.lime, small: true, onTap: _starting ? null : _startHotspot),
        if (_hotspotError != null) ...[const SizedBox(height: 12), Notice(_hotspotError!)],
      ]),
    );
  }
}
