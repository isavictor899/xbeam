import 'package:flutter/material.dart';

import '../../core/format.dart';
import '../../core/store.dart';
import '../kit.dart';
import '../nav.dart';
import '../widgets/cards.dart';

const kinds = [
  ('all', 'All'),
  ('video', 'Movies'),
  ('image', 'Photos'),
  ('audio', 'Music'),
  ('received', 'From laptop'),
  ('outbox', 'Outbox'),
  ('file', 'Files'),
];

class LibraryScreen extends StatefulWidget {
  const LibraryScreen({super.key});
  @override
  State<LibraryScreen> createState() => _LibraryScreenState();
}

class _LibraryScreenState extends State<LibraryScreen> {
  String _q = '';
  String _sort = 'new';

  List<MediaItem> _filter(Library lib, String kind) {
    Iterable<MediaItem> l = switch (kind) {
      'all' => lib.items.where((x) => !x.inOutbox),
      'received' => lib.received.map((id) => lib.byId[id]).whereType<MediaItem>(),
      'outbox' => lib.items.where((x) => x.inOutbox),
      _ => lib.items.where((x) => x.kind == kind),
    };
    if (_q.isNotEmpty) {
      final words = _q.toLowerCase().split(RegExp(r'\s+'));
      l = l.where((x) {
        final n = '${prettyTitle(x.name).title} ${x.name} ${x.relPath}'.toLowerCase();
        return words.every(n.contains);
      });
    }
    final list = l.toList();
    switch (_sort) {
      case 'size':
        list.sort((a, b) => b.size.compareTo(a.size));
        break;
      case 'name':
        list.sort((a, b) => prettyTitle(a.name).title.toLowerCase().compareTo(prettyTitle(b.name).title.toLowerCase()));
        break;
      case 'plays':
        list.sort((a, b) => (lib.plays[b.id] ?? 0).compareTo(lib.plays[a.id] ?? 0));
        break;
      default:
        if (kind != 'received') list.sort((a, b) => b.addedAt.compareTo(a.addedAt));
    }
    return list;
  }

  @override
  Widget build(BuildContext context) {
    final pad = MediaQuery.paddingOf(context);
    return ValueListenableBuilder<String>(
      valueListenable: Nav.libraryKind,
      builder: (context, kind, _) => ValueListenableBuilder<Library>(
        valueListenable: Store.i.library,
        builder: (context, lib, _) {
          final list = _filter(lib, kind);
          final squares = kind == 'image';
          return CustomScrollView(
            physics: const BouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
            slivers: [
              SliverPadding(
                padding: EdgeInsets.fromLTRB(20, pad.top + 84, 20, 0),
                sliver: SliverToBoxAdapter(
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    const PageHead('Library', 'Everything on your phone'),
                    SizedBox(
                      height: 44,
                      child: ListView(
                        scrollDirection: Axis.horizontal,
                        children: [
                          Glass(
                            pill: true,
                            padding: const EdgeInsets.all(4),
                            child: Row(children: [
                              for (final (k, label) in kinds) _Seg(label, on: k == kind, onTap: () => Nav.libraryKind.value = k),
                            ]),
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(height: 12),
                    Row(children: [
                      Expanded(child: _SearchField(onChanged: (v) => setState(() => _q = v.trim()))),
                      const SizedBox(width: 10),
                      _SortButton(value: _sort, onChanged: (v) => setState(() => _sort = v)),
                    ]),
                    const SizedBox(height: 18),
                  ]),
                ),
              ),
              if (list.isEmpty)
                SliverToBoxAdapter(
                  child: Padding(
                    padding: const EdgeInsets.all(24),
                    child: Text(kind == 'outbox' ? 'Nothing here yet. Use Send to offer files to your laptop.' : 'Nothing here yet.', style: const TextStyle(color: XB.faint)),
                  ),
                )
              else
                SliverPadding(
                  padding: const EdgeInsets.symmetric(horizontal: 20),
                  sliver: SliverLayoutBuilder(builder: (context, c) {
                    final cols = squares ? 3 : (c.crossAxisExtent > 700 ? 3 : 2);
                    const gap = 12.0;
                    final cw = (c.crossAxisExtent - gap * (cols - 1)) / cols;
                    return SliverGrid(
                      gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                        crossAxisCount: cols,
                        mainAxisSpacing: gap,
                        crossAxisSpacing: gap,
                        childAspectRatio: squares ? 1 : 16 / 9,
                      ),
                      delegate: SliverChildBuilderDelegate(
                        (context, i) {
                          final x = list[i];
                          if (x.isVideo) return PosterCard(x, width: cw);
                          return MediaCard(x, width: cw, square: squares);
                        },
                        childCount: list.length,
                      ),
                    );
                  }),
                ),
              SliverToBoxAdapter(child: SizedBox(height: 120 + pad.bottom)),
            ],
          );
        },
      ),
    );
  }
}

class _Seg extends StatelessWidget {
  final String label;
  final bool on;
  final VoidCallback onTap;
  const _Seg(this.label, {required this.on, required this.onTap});
  @override
  Widget build(BuildContext context) => GestureDetector(
        onTap: onTap,
        child: AnimatedContainer(
          duration: XB.fast,
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
          decoration: BoxDecoration(color: on ? Colors.white : Colors.transparent, borderRadius: BorderRadius.circular(999)),
          child: Text(label, style: TextStyle(fontWeight: FontWeight.w600, fontSize: 13.5, color: on ? Colors.black : XB.muted)),
        ),
      );
}

class Segmented extends StatelessWidget {
  final List<(String, String)> options;
  final String value;
  final ValueChanged<String> onChanged;
  const Segmented({super.key, required this.options, required this.value, required this.onChanged});
  @override
  Widget build(BuildContext context) => Glass(
        pill: true,
        padding: const EdgeInsets.all(4),
        child: Row(mainAxisSize: MainAxisSize.min, children: [
          for (final (k, l) in options) _Seg(l, on: k == value, onTap: () => onChanged(k)),
        ]),
      );
}

class _SearchField extends StatelessWidget {
  final ValueChanged<String> onChanged;
  const _SearchField({required this.onChanged});
  @override
  Widget build(BuildContext context) => TextField(
        onChanged: onChanged,
        style: const TextStyle(fontSize: 15),
        decoration: InputDecoration(
          hintText: 'Search',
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
      );
}

class _SortButton extends StatelessWidget {
  final String value;
  final ValueChanged<String> onChanged;
  const _SortButton({required this.value, required this.onChanged});
  static const _labels = {'new': 'Newest', 'size': 'Largest', 'name': 'Name', 'plays': 'Most played'};
  @override
  Widget build(BuildContext context) => PopupMenuButton<String>(
        initialValue: value,
        onSelected: onChanged,
        color: const Color(0xFF1A1C17),
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14), side: const BorderSide(color: XB.border)),
        itemBuilder: (_) => [for (final e in _labels.entries) PopupMenuItem(value: e.key, child: Text(e.value))],
        child: Container(
          height: 44,
          padding: const EdgeInsets.symmetric(horizontal: 14),
          decoration: BoxDecoration(color: const Color(0x12FFFFFF), borderRadius: BorderRadius.circular(999), border: Border.all(color: XB.border)),
          child: Row(mainAxisSize: MainAxisSize.min, children: [
            Text(_labels[value]!, style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 14)),
            const SizedBox(width: 4),
            const Icon(Icons.expand_more_rounded, size: 18, color: XB.muted),
          ]),
        ),
      );
}
