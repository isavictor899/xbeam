import 'package:flutter/material.dart';

import '../../core/format.dart';
import '../../core/native.dart';
import '../../core/store.dart';
import '../kit.dart';
import '../nav.dart';
import 'player.dart';

class SendScreen extends StatelessWidget {
  const SendScreen({super.key});

  Future<void> _added(Future<dynamic> f) async {
    final r = await f;
    final m = r is Map ? r : const {};
    final n = (m['added'] as num? ?? 0).toInt();
    if (n > 0) {
      Toasts.ok('$n ${n == 1 ? 'file' : 'files'} ready', 'Your laptop can save or stream them now.');
      Store.i.loadLibrary();
    } else if (m['error'] != null) {
      Toasts.err('Couldn’t add', m['error'] as String);
    }
  }

  @override
  Widget build(BuildContext context) {
    final pad = MediaQuery.paddingOf(context);
    return ListView(
      physics: const BouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
      padding: EdgeInsets.fromLTRB(20, pad.top + 84, 20, 120 + pad.bottom),
      children: [
        const PageHead('Send', 'Beam to your laptop',
            sub: 'Files you add here appear on the laptop instantly, ready to save or stream. Nothing is copied until the laptop asks for it.'),
        Glass(
          radius: 28,
          padding: const EdgeInsets.all(26),
          child: Column(children: [
            Container(
              width: 70,
              height: 70,
              decoration: BoxDecoration(color: XB.lime, borderRadius: BorderRadius.circular(22), boxShadow: const [BoxShadow(color: Color(0x4DC8FF00), blurRadius: 36, offset: Offset(0, 12))]),
              child: const Icon(Icons.north_rounded, size: 34, color: XB.bg1),
            ),
            const SizedBox(height: 18),
            const Text('Pick what to send', style: TextStyle(fontSize: 26, fontWeight: FontWeight.w800, letterSpacing: -1)),
            const SizedBox(height: 8),
            const Text('Tip: in any app, tap Share → X Beam to send straight to the laptop.', textAlign: TextAlign.center, style: XB.body),
            const SizedBox(height: 20),
            Wrap(alignment: WrapAlignment.center, spacing: 10, runSpacing: 10, children: [
              Btn('Pick files', icon: Icons.add_rounded, onTap: () => _added(Native.call<dynamic>('pickFiles'))),
              Btn('Pick folder', icon: Icons.folder_outlined, kind: BtnKind.glass, onTap: () => _added(Native.call<dynamic>('pickFolder'))),
              Btn('Browse files & apps', icon: Icons.apps_rounded, kind: BtnKind.glass, onTap: () => Nav.go(XTab.files)),
              Btn('Send clipboard', icon: Icons.content_paste_rounded, kind: BtnKind.glass, onTap: () async {
                final text = await Native.call<String>('clipboardText') ?? '';
                if (text.isEmpty) {
                  Toasts.show('Clipboard is empty', body: 'Copy something first, then tap again.');
                  return;
                }
                try {
                  await Store.i.post('clipboard', {'text': text});
                  Toasts.show('Sent to laptop', body: text, icon: Icons.content_paste_rounded);
                } catch (e) {
                  Toasts.err('Couldn’t send', '$e');
                }
              }),
            ]),
          ]),
        ),
        const SizedBox(height: 16),
        ValueListenableBuilder<Library>(
          valueListenable: Store.i.library,
          builder: (context, lib, _) {
            final out = lib.items.where((x) => x.inOutbox).toList();
            final recv = lib.received.map((id) => lib.byId[id]).whereType<MediaItem>().take(8).toList();
            final total = out.fold<int>(0, (s, x) => s + x.size);
            return Column(children: [
              Glass(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Row(children: [
                    const Expanded(child: Text('Outbox', style: XB.h2)),
                    if (out.isNotEmpty) Text('${out.length} · ${fmtBytes(total)}', style: XB.small),
                  ]),
                  const SizedBox(height: 12),
                  if (out.isEmpty)
                    const Text('Empty. Pick files above or share to X Beam from any app.', style: TextStyle(color: XB.faint))
                  else
                    for (final x in out)
                      ItemRow(x, trailing: IconButton(
                        icon: const Icon(Icons.close_rounded, color: XB.muted),
                        onPressed: () async {
                          try {
                            await Store.i.delete('outbox/${Uri.encodeComponent(x.id)}');
                          } catch (_) {}
                          Store.i.loadLibrary();
                        },
                      )),
                ]),
              ),
              const SizedBox(height: 16),
              Glass(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  const Text('From your laptop', style: XB.h2),
                  const SizedBox(height: 12),
                  if (recv.isEmpty)
                    const Text('Files your laptop sends land here, sorted into Movies, Pictures, Music and Download.', style: TextStyle(color: XB.faint))
                  else
                    for (final x in recv) ItemRow(x, onTap: () => openItem(context, x)),
                ]),
              ),
            ]);
          },
        ),
        const SizedBox(height: 16),
        Glass(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            const Text('Clipboard', style: XB.h2),
            const SizedBox(height: 12),
            ValueListenableBuilder<List<ClipEntry>>(
              valueListenable: Store.i.clips,
              builder: (context, clips, _) => clips.isEmpty
                  ? const Text('Text sent between phone and laptop shows up here.', style: TextStyle(color: XB.faint))
                  : Column(children: [
                      for (final c in clips.take(8))
                        _Row(
                          icon: c.from == 'phone' ? Icons.smartphone_rounded : Icons.laptop_rounded,
                          title: c.text,
                          sub: 'From ${c.from} · ${fmtAgo(c.at)}',
                          trailing: IconButton(
                            icon: const Icon(Icons.copy_rounded, color: XB.muted, size: 20),
                            onPressed: () async {
                              await Native.call<bool>('setClipboard', {'text': c.text});
                              Toasts.ok('Copied');
                            },
                          ),
                        ),
                    ]),
            ),
          ]),
        ),
      ],
    );
  }
}

/// List row for a file: thumbnail or kind icon, name, size.
class ItemRow extends StatelessWidget {
  final MediaItem item;
  final Widget? trailing;
  final VoidCallback? onTap;
  const ItemRow(this.item, {super.key, this.trailing, this.onTap});
  @override
  Widget build(BuildContext context) {
    final icon = Container(
      width: 44,
      height: 44,
      decoration: BoxDecoration(color: const Color(0x12FFFFFF), borderRadius: BorderRadius.circular(11)),
      child: Icon(kindIcon(item.kind), color: XB.lime, size: 20),
    );
    return _Row(
      leading: item.isVideo || item.isImage
          ? ClipRRect(borderRadius: BorderRadius.circular(11), child: SizedBox(width: 44, height: 44, child: NetThumb(id: item.id, w: 120, h: 120, displayWidth: 44, fallback: icon)))
          : icon,
      title: '${item.relPath.isNotEmpty && item.inOutbox ? '${item.relPath}/' : ''}${item.inOutbox ? item.name : prettyTitle(item.name).title}',
      sub: [fmtBytes(item.size), if (!item.inOutbox && item.relPath.isNotEmpty) item.relPath].join(' · '),
      trailing: trailing,
      onTap: onTap,
    );
  }
}

class _Row extends StatelessWidget {
  final Widget? leading;
  final IconData? icon;
  final String title, sub;
  final Widget? trailing;
  final VoidCallback? onTap;
  const _Row({this.leading, this.icon, required this.title, required this.sub, this.trailing, this.onTap});
  @override
  Widget build(BuildContext context) => Padding(
        padding: const EdgeInsets.only(bottom: 8),
        child: Pressable(
          onTap: onTap,
          scale: onTap == null ? 1 : 0.98,
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
            decoration: BoxDecoration(color: const Color(0x09FFFFFF), borderRadius: BorderRadius.circular(14), border: Border.all(color: XB.hair)),
            child: Row(children: [
              leading ??
                  Container(
                    width: 40,
                    height: 40,
                    decoration: BoxDecoration(color: const Color(0x12FFFFFF), borderRadius: BorderRadius.circular(11)),
                    child: Icon(icon, color: XB.lime, size: 19),
                  ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text(title, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 14.5)),
                  const SizedBox(height: 3),
                  Text(sub, maxLines: 1, overflow: TextOverflow.ellipsis, style: XB.small),
                ]),
              ),
              if (trailing != null) trailing!,
            ]),
          ),
        ),
      );
}

/// Public row for other screens.
class InfoRow extends StatelessWidget {
  final IconData icon;
  final String title, sub;
  final Widget? leading, trailing;
  const InfoRow({super.key, required this.icon, required this.title, required this.sub, this.leading, this.trailing});
  @override
  Widget build(BuildContext context) => _Row(icon: icon, leading: leading, title: title, sub: sub, trailing: trailing);
}
