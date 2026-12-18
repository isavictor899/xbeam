import 'package:flutter/material.dart';

import '../../core/format.dart';
import '../../core/store.dart';
import '../kit.dart';
import '../nav.dart';
import '../widgets/cards.dart';

class HomeScreen extends StatelessWidget {
  const HomeScreen({super.key});

  @override
  Widget build(BuildContext context) {
    final w = MediaQuery.sizeOf(context).width;
    final wide = w * 0.78 > 340 ? 340.0 : w * 0.78;
    const poster = 132.0;
    return ValueListenableBuilder<Library>(
      valueListenable: Store.i.library,
      builder: (context, lib, _) {
        final videos = lib.items.where((x) => x.isVideo).toList();
        final progIds = lib.progress.entries.toList()..sort((a, b) => b.value.at.compareTo(a.value.at));
        final heroItems = <MediaItem>[
          ...progIds.map((e) => lib.byId[e.key]).whereType<MediaItem>().where((x) => x.isVideo),
          ...videos,
        ].fold<List<MediaItem>>([], (acc, x) => acc.contains(x) ? acc : (acc..add(x))).take(5).toList();

        final cont = progIds.where((e) => lib.byId[e.key] != null).map((e) {
          final it = lib.byId[e.key]!, p = e.value;
          return PosterCard(it, width: wide, progress: p.fraction, sub: '${fmtDuration((p.dur - p.pos) * 1000)} left');
        }).toList();
        final up = lib.upNext.map((id) => lib.byId[id]).whereType<MediaItem>().map((x) => _card(x, wide)).toList();
        final outbox = lib.items.where((x) => x.inOutbox).map((x) => _card(x, wide, badge: 'Outbox')).toList();
        final plays = lib.plays;
        final top = [...videos]..sort((a, b) {
            final c = (plays[b.id] ?? 0).compareTo(plays[a.id] ?? 0);
            return c != 0 ? c : b.size.compareTo(a.size);
          });
        final recv = lib.received.map((id) => lib.byId[id]).whereType<MediaItem>().take(20).map((x) => _card(x, wide)).toList();
        final photos = lib.items.where((x) => x.isImage).take(24).map((x) => MediaCard(x, width: 150, square: true)).toList();

        List<MediaItem> by(String k) => switch (k) {
              'received' => lib.received.map((id) => lib.byId[id]).whereType<MediaItem>().toList(),
              'outbox' => lib.items.where((x) => x.inOutbox).toList(),
              _ => lib.items.where((x) => x.kind == k).toList(),
            };
        final collections = <Widget>[];
        for (final (k, kicker, title, colors) in const [
          ('video', 'Collection', 'Movies & Videos', [Color(0xFF8FB800), Color(0xFF0F3D2A)]),
          ('image', 'Collection', 'Photos', [Color(0xFF1B8F66), Color(0xFF0B0D0A)]),
          ('received', 'Beamed', 'From your laptop', [Color(0xFFB8D94A), Color(0xFF151815)]),
          ('audio', 'Collection', 'Music', [Color(0xFF3FBF86), Color(0xFF0B0D0A)]),
          ('outbox', 'Ready to send', 'Outbox', [Color(0xFF6E7F2E), Color(0xFF121410)]),
        ]) {
          final list = by(k);
          if (list.isEmpty) continue;
          final cover = list.where((x) => x.isVideo || x.isImage).firstOrNull;
          collections.add(CollectionCard(
            kicker: kicker,
            title: title,
            count: '${list.length} item${list.length > 1 ? 's' : ''}',
            cover: cover,
            tint: colors,
            width: wide + 10,
            onTap: () => Nav.go(XTab.library, kind: k),
          ));
        }

        final ws = wide * 9 / 16;
        return CustomScrollView(
          physics: const BouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
          slivers: [
            SliverToBoxAdapter(child: HeroCarousel(heroItems, key: ValueKey(heroItems.map((e) => e.id).join()))),
            SliverList(
              delegate: SliverChildListDelegate([
                Lane(title: 'Continue Watching', height: ws, children: cont),
                Lane(title: 'Up Next', height: ws, children: up),
                Lane(title: 'Waiting for your laptop', height: ws, children: outbox, action: 'See all', onAction: () => Nav.go(XTab.library, kind: 'outbox')),
                Lane(
                  title: 'Top Charts',
                  height: poster * 1.5,
                  spacing: 6,
                  children: [for (var i = 0; i < top.length && i < 10; i++) RankCard(top[i], i + 1, posterWidth: poster)],
                  action: 'See all',
                  onAction: () => Nav.go(XTab.library, kind: 'video'),
                ),
                Lane(title: 'Beamed from your laptop', height: ws, children: recv, action: 'See all', onAction: () => Nav.go(XTab.library, kind: 'received')),
                Lane(title: 'Featured Collections', height: (wide + 10) * 9 / 16, children: collections),
                Lane(title: 'Photos', height: 150, children: photos, action: 'See all', onAction: () => Nav.go(XTab.library, kind: 'image')),
                SizedBox(height: 120 + MediaQuery.paddingOf(context).bottom),
              ]),
            ),
          ],
        );
      },
    );
  }

  static Widget _card(MediaItem x, double width, {String? badge}) =>
      x.isVideo ? PosterCard(x, width: width, badge: badge) : MediaCard(x, width: width, badge: badge);
}
