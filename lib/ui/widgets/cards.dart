import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../../core/format.dart';
import '../../core/store.dart';
import '../kit.dart';
import '../nav.dart';
import '../screens/player.dart';

/// The film's grading colour (lime → teal family, stable per title).
Color toneFor(String name) => HSLColor.fromAHSL(1, hueOf(name), 0.75, 0.42).toColor();

// ---------------------------------------------------------------- video poster template

class PosterCard extends StatelessWidget {
  final MediaItem item;
  final bool wide;
  final double width;
  final double? progress;
  final String? sub;
  final String? badge;
  const PosterCard(this.item, {super.key, this.wide = true, required this.width, this.progress, this.sub, this.badge});

  double get height => wide ? width * 9 / 16 : width * 1.5;

  @override
  Widget build(BuildContext context) {
    final t = prettyTitle(item.name);
    final tone = toneFor(item.name);
    // small cards (2-column grid) get fewer badges so they stay on one line
    final pills = mediaPills(item.name, item.width, item.height).take(!wide ? 2 : width < 240 ? 1 : 3).toList();
    final kicker = [t.year, if (wide && item.durationMs > 0) fmtDuration(item.durationMs)].where((s) => s.isNotEmpty).join(' · ');
    final info = sub ?? (wide ? fmtBytes(item.size) : fmtDuration(item.durationMs));
    final inner = width - 26;
    final longest = t.title.split(RegExp(r'\s+')).fold<int>(1, (m, w) => math.max(m, w.length));
    final titleSize = wide
        ? math.min(23.0, math.max(16.0, inner / (t.title.length.clamp(10, 40) * 0.42)))
        : math.min(22.0, inner / (longest * 0.66)).clamp(12.0, 22.0);

    return Pressable(
      onTap: () => openItem(context, item),
      child: SizedBox(
        width: width,
        height: height,
        child: ClipRRect(
          borderRadius: BorderRadius.circular(14),
          child: Stack(fit: StackFit.expand, children: [
            const ColoredBox(color: XB.card),
            NetThumb(
              id: item.id,
              w: wide ? 480 : 300,
              h: wide ? 270 : 450,
              displayWidth: width,
              fallback: TypoPoster(t.title, tone, wide: wide),
            ),
            // colour grade in the film's tone
            DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: [tone.withAlpha(0), tone.withAlpha(70)],
                ),
              ),
            ),
            DecoratedBox(
              decoration: BoxDecoration(
                gradient: wide
                    ? const LinearGradient(begin: Alignment.centerLeft, end: Alignment.centerRight, stops: [0, 0.6], colors: [Color(0xC7040503), Color(0x00040503)])
                    : const LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, stops: [0, 0.3, 0.45, 1], colors: [Color(0x59000000), Color(0x00000000), Color(0x00000000), Color(0xEB040503)]),
              ),
            ),
            if (wide)
              const DecoratedBox(
                decoration: BoxDecoration(
                  gradient: LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, stops: [0.4, 1], colors: [Color(0x00040503), Color(0xD9040503)]),
                ),
              ),
            if (badge != null) Positioned(left: 10, top: 10, child: Pill(badge!, lime: true)),
            Positioned(
              left: 13,
              right: 13,
              bottom: progress != null ? 22 : 12,
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisSize: MainAxisSize.min, children: [
                if (kicker.isNotEmpty) ...[
                  Row(children: [
                    Container(width: 14, height: 2, color: XB.lime),
                    const SizedBox(width: 7),
                    Text(kicker.toUpperCase(), style: const TextStyle(fontSize: 10, fontWeight: FontWeight.w700, letterSpacing: 1.6, color: Color(0xB8FFFFFF))),
                  ]),
                  const SizedBox(height: 5),
                ],
                Text(
                  wide ? t.title : t.title.toUpperCase(),
                  maxLines: wide ? 2 : 3,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    fontSize: titleSize,
                    fontWeight: FontWeight.w800,
                    height: 0.95,
                    letterSpacing: wide ? -titleSize * 0.045 : -titleSize * 0.03,
                    color: Colors.white,
                    shadows: const [Shadow(color: Color(0x8C000000), blurRadius: 16)],
                  ),
                ),
                const SizedBox(height: 8),
                Row(children: [
                  for (var i = 0; i < pills.length; i++) ...[
                    Flexible(flex: 0, child: _Badge(pills[i], hl: i == 0 && pills[i] == '4K')),
                    const SizedBox(width: 5),
                  ],
                  if (info.isNotEmpty)
                    Flexible(
                      child: Text(info, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 11.5, color: Color(0xB3FFFFFF), fontWeight: FontWeight.w500)),
                    ),
                ]),
              ]),
            ),
            if (progress != null)
              Positioned(
                left: 13,
                right: 13,
                bottom: 10,
                child: ClipRRect(
                  borderRadius: BorderRadius.circular(4),
                  child: LinearProgressIndicator(value: progress!.clamp(0.03, 1.0), minHeight: 4, backgroundColor: const Color(0x38FFFFFF), color: Colors.white),
                ),
              ),
            IgnorePointer(
              child: DecoratedBox(
                decoration: BoxDecoration(borderRadius: BorderRadius.circular(14), border: Border.all(color: const Color(0x14FFFFFF))),
              ),
            ),
          ]),
        ),
      ),
    );
  }
}

class _Badge extends StatelessWidget {
  final String text;
  final bool hl;
  const _Badge(this.text, {this.hl = false});
  @override
  Widget build(BuildContext context) => Container(
        padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2.5),
        decoration: BoxDecoration(
          color: hl ? const Color(0xEBFFFFFF) : const Color(0x40000000),
          borderRadius: BorderRadius.circular(5),
          border: hl ? null : Border.all(color: const Color(0x59FFFFFF)),
        ),
        child: Text(text, style: TextStyle(fontSize: 9.5, fontWeight: FontWeight.w800, letterSpacing: 0.4, color: hl ? Colors.black : const Color(0xEBFFFFFF))),
      );
}

/// Poster for videos with no usable frame: tone glow, scanlines, giant initial.
class TypoPoster extends StatelessWidget {
  final String title;
  final Color tone;
  final bool wide;
  const TypoPoster(this.title, this.tone, {super.key, this.wide = true});
  @override
  Widget build(BuildContext context) {
    final m = RegExp(r'[A-Za-z0-9]').firstMatch(title);
    final initial = (m?.group(0) ?? 'X').toUpperCase();
    return Stack(fit: StackFit.expand, children: [
      DecoratedBox(
        decoration: BoxDecoration(
          gradient: RadialGradient(center: const Alignment(0.8, -0.9), radius: 1.1, colors: [tone.withAlpha(200), const Color(0xFF0A0C08)]),
        ),
      ),
      Positioned(
        right: wide ? 8 : -10,
        top: wide ? -30 : -20,
        child: Text(initial,
            style: TextStyle(fontSize: wide ? 180 : 210, fontWeight: FontWeight.w900, height: 1, letterSpacing: -8, color: const Color(0x14FFFFFF))),
      ),
    ]);
  }
}

// ---------------------------------------------------------------- other cards

class MediaCard extends StatelessWidget {
  final MediaItem item;
  final double width;
  final bool square;
  final String? badge;
  const MediaCard(this.item, {super.key, required this.width, this.square = false, this.badge});
  @override
  Widget build(BuildContext context) {
    final h = square ? width : width * 9 / 16;
    final tone = toneFor(item.name);
    final placeholder = DecoratedBox(
      decoration: BoxDecoration(gradient: LinearGradient(begin: Alignment.topLeft, end: Alignment.bottomRight, colors: [tone.withAlpha(60), XB.bg1])),
      child: Align(alignment: const Alignment(0, -0.35), child: Icon(kindIcon(item.kind), size: 36, color: const Color(0x99C8FF00))),
    );
    return Pressable(
      onTap: () => openItem(context, item),
      child: SizedBox(
        width: width,
        height: h,
        child: ClipRRect(
          borderRadius: BorderRadius.circular(14),
          child: Stack(fit: StackFit.expand, children: [
            item.isImage || item.isVideo
                ? NetThumb(id: item.id, w: square ? 320 : 480, h: square ? 320 : 270, displayWidth: width, fallback: placeholder)
                : placeholder,
            const DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, stops: [0.45, 1], colors: [Color(0x00000000), Color(0xD1000000)]),
              ),
            ),
            if (badge != null) Positioned(left: 10, top: 10, child: Pill(badge!, lime: true)),
            Positioned(
              left: 13,
              right: 13,
              bottom: 11,
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisSize: MainAxisSize.min, children: [
                Text(prettyTitle(item.name).title, maxLines: 2, overflow: TextOverflow.ellipsis, style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 14.5, height: 1.2)),
                const SizedBox(height: 2),
                Text(fmtBytes(item.size), style: XB.small),
              ]),
            ),
          ]),
        ),
      ),
    );
  }
}

/// "Top Charts": big outlined rank number behind a 2:3 poster.
class RankCard extends StatelessWidget {
  final MediaItem item;
  final int rank;
  final double posterWidth;
  const RankCard(this.item, this.rank, {super.key, this.posterWidth = 138});
  @override
  Widget build(BuildContext context) {
    final h = posterWidth * 1.5;
    return SizedBox(
      width: posterWidth + 58,
      height: h,
      child: Stack(clipBehavior: Clip.none, children: [
        Positioned(
          left: 0,
          bottom: -h * 0.09,
          child: Stack(children: [
            Text('$rank', style: const TextStyle(fontSize: 150, fontWeight: FontWeight.w900, letterSpacing: -12, height: 1, color: Color(0x0FFFFFFF))),
            Text('$rank',
                style: TextStyle(
                  fontSize: 150,
                  fontWeight: FontWeight.w900,
                  letterSpacing: -12,
                  height: 1,
                  foreground: Paint()
                    ..style = PaintingStyle.stroke
                    ..strokeWidth = 1.5
                    ..color = const Color(0x47FFFFFF),
                )),
          ]),
        ),
        Positioned(right: 0, top: 0, child: PosterCard(item, wide: false, width: posterWidth)),
      ]),
    );
  }
}

class CollectionCard extends StatelessWidget {
  final String kicker, title, count;
  final MediaItem? cover;
  final List<Color> tint;
  final double width;
  final VoidCallback onTap;
  const CollectionCard({super.key, required this.kicker, required this.title, required this.count, this.cover, required this.tint, required this.width, required this.onTap});
  @override
  Widget build(BuildContext context) {
    final bg = DecoratedBox(decoration: BoxDecoration(gradient: LinearGradient(begin: Alignment.topLeft, end: Alignment.bottomRight, colors: tint)));
    return Pressable(
      onTap: onTap,
      child: SizedBox(
        width: width,
        height: width * 9 / 16,
        child: ClipRRect(
          borderRadius: BorderRadius.circular(16),
          child: Stack(fit: StackFit.expand, children: [
            bg,
            if (cover != null) Opacity(opacity: 0.55, child: NetThumb(id: cover!.id, w: 480, h: 270, displayWidth: width, fallback: const SizedBox())),
            DecoratedBox(decoration: BoxDecoration(gradient: LinearGradient(begin: Alignment.topLeft, end: Alignment.bottomRight, colors: [tint.first.withAlpha(90), const Color(0x00000000)]))),
            const DecoratedBox(
              decoration: BoxDecoration(gradient: LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, stops: [0.35, 1], colors: [Color(0x00000000), Color(0xD9000000)])),
            ),
            Positioned(
              left: 18,
              right: 18,
              bottom: 16,
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisSize: MainAxisSize.min, children: [
                Text(kicker.toUpperCase(), style: const TextStyle(color: XB.lime, fontSize: 11, fontWeight: FontWeight.w800, letterSpacing: 1.6)),
                const SizedBox(height: 4),
                Text(title, style: const TextStyle(fontSize: 24, fontWeight: FontWeight.w800, letterSpacing: -0.9, height: 1.05)),
                const SizedBox(height: 3),
                Text(count, style: XB.small),
              ]),
            ),
          ]),
        ),
      ),
    );
  }
}

// ---------------------------------------------------------------- swimlane

class Lane extends StatelessWidget {
  final String title;
  final String? action;
  final VoidCallback? onAction;
  final double height;
  final List<Widget> children;
  final double spacing;
  const Lane({super.key, required this.title, required this.height, required this.children, this.action, this.onAction, this.spacing = 14});
  @override
  Widget build(BuildContext context) {
    if (children.isEmpty) return const SizedBox.shrink();
    return Padding(
      padding: const EdgeInsets.only(top: 26),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        SectionTitle(title, action: action, onAction: onAction, padding: const EdgeInsets.symmetric(horizontal: 20)),
        SizedBox(
          height: height + 30,
          child: ListView.separated(
            scrollDirection: Axis.horizontal,
            padding: const EdgeInsets.fromLTRB(20, 12, 20, 18),
            physics: const BouncingScrollPhysics(),
            itemCount: children.length,
            separatorBuilder: (_, __) => SizedBox(width: spacing),
            itemBuilder: (_, i) => Align(alignment: Alignment.topLeft, child: children[i]),
          ),
        ),
      ]),
    );
  }
}

// ---------------------------------------------------------------- hero carousel

class HeroCarousel extends StatefulWidget {
  final List<MediaItem> items;
  const HeroCarousel(this.items, {super.key});
  @override
  State<HeroCarousel> createState() => _HeroCarouselState();
}

class _HeroCarouselState extends State<HeroCarousel> {
  final _pc = PageController();
  Timer? _timer;
  int _page = 0;

  @override
  void initState() {
    super.initState();
    _timer = Timer.periodic(const Duration(seconds: 8), (_) {
      if (!mounted || widget.items.length < 2 || !_pc.hasClients) return;
      if (!TickerMode.of(context)) return; // tab not visible
      _pc.animateToPage((_page + 1) % widget.items.length, duration: const Duration(milliseconds: 700), curve: XB.ease);
    });
  }

  @override
  void dispose() {
    _timer?.cancel();
    _pc.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final size = MediaQuery.sizeOf(context);
    final h = (size.height * 0.72).clamp(460.0, 720.0);
    if (widget.items.isEmpty) return SizedBox(height: h, child: const _EmptyHero());
    return SizedBox(
      height: h,
      child: Stack(children: [
        PageView.builder(
          controller: _pc,
          itemCount: widget.items.length,
          onPageChanged: (i) => setState(() => _page = i),
          itemBuilder: (_, i) => _HeroSlide(widget.items[i], first: i == 0),
        ),
        if (widget.items.length > 1)
          Positioned(
            left: 20,
            bottom: 18,
            child: Glass(
              pill: true,
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
              child: Row(mainAxisSize: MainAxisSize.min, children: [
                for (var i = 0; i < widget.items.length; i++)
                  AnimatedContainer(
                    duration: XB.med,
                    curve: XB.ease,
                    margin: const EdgeInsets.symmetric(horizontal: 3),
                    width: i == _page ? 24 : 7,
                    height: 7,
                    decoration: BoxDecoration(color: i == _page ? Colors.white : const Color(0x59FFFFFF), borderRadius: BorderRadius.circular(9)),
                  ),
              ]),
            ),
          ),
      ]),
    );
  }
}

class _HeroSlide extends StatelessWidget {
  final MediaItem item;
  final bool first;
  const _HeroSlide(this.item, {this.first = false});
  @override
  Widget build(BuildContext context) {
    final lib = Store.i.library.value;
    final t = prettyTitle(item.name);
    final prog = lib.progress[item.id];
    final inUp = lib.upNext.contains(item.id);
    final fromLaptop = lib.received.contains(item.id);
    final pills = mediaPills(item.name, item.width, item.height);
    final w = MediaQuery.sizeOf(context).width;
    return Stack(fit: StackFit.expand, children: [
      NetThumb(id: item.id, w: 1280, h: 720, displayWidth: w, fallback: const _HeroPlaceholder()),
      const DecoratedBox(
        decoration: BoxDecoration(
          gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            stops: [0, 0.25, 0.5, 1],
            colors: [Color(0x80000000), Color(0x00000000), Color(0x8C000000), XB.bg0],
          ),
        ),
      ),
      Positioned(
        left: 20,
        right: 20,
        bottom: 58,
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisSize: MainAxisSize.min, children: [
          Eyebrow(prog != null ? 'Continue watching' : first ? 'Newest on your phone' : 'Featured'),
          const SizedBox(height: 14),
          Text(t.title,
              maxLines: 3,
              overflow: TextOverflow.ellipsis,
              style: const TextStyle(fontSize: 46, fontWeight: FontWeight.w800, height: 0.93, letterSpacing: -2.3, shadows: [Shadow(color: Color(0x73000000), blurRadius: 30)])),
          const SizedBox(height: 14),
          Text([fromLaptop ? 'Beamed from your laptop' : 'On your phone', if (item.relPath.isNotEmpty) item.relPath, 'added ${fmtAgo(item.addedAt)}'].join(' · '),
              maxLines: 2, overflow: TextOverflow.ellipsis, style: XB.body),
          const SizedBox(height: 14),
          Wrap(spacing: 7, runSpacing: 7, children: [
            for (final p in pills) Pill(p),
            if (t.year.isNotEmpty) Pill(t.year, outline: true),
            if (item.durationMs > 0) Pill(fmtDuration(item.durationMs), outline: true),
            Pill(fmtBytes(item.size), outline: true),
          ]),
          const SizedBox(height: 22),
          Row(children: [
            Btn(prog != null ? 'Resume' : 'Play', icon: Icons.play_arrow_rounded, onTap: () => openItem(context, item)),
            const SizedBox(width: 12),
            Btn(inUp ? 'In Up Next' : 'Up Next', icon: inUp ? Icons.check_rounded : Icons.add_rounded, kind: BtnKind.glass, onTap: () async {
              await Store.i.toggleUpNext(item);
              Toasts.ok(inUp ? 'Removed from Up Next' : 'Added to Up Next', t.title);
            }),
          ]),
        ]),
      ),
    ]);
  }
}

class _HeroPlaceholder extends StatelessWidget {
  const _HeroPlaceholder();
  @override
  Widget build(BuildContext context) => const DecoratedBox(
        decoration: BoxDecoration(
          gradient: RadialGradient(center: Alignment(0.7, -0.4), radius: 1.2, colors: [Color(0x59C8FF00), Color(0x1A2EE59D), Color(0xFF050605)], stops: [0, 0.45, 1]),
        ),
      );
}

class _EmptyHero extends StatelessWidget {
  const _EmptyHero();
  @override
  Widget build(BuildContext context) => Stack(fit: StackFit.expand, children: [
        const _HeroPlaceholder(),
        const DecoratedBox(
          decoration: BoxDecoration(gradient: LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, stops: [0.5, 1], colors: [Color(0x00000000), XB.bg0])),
        ),
        Positioned(
          left: 20,
          right: 20,
          bottom: 58,
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisSize: MainAxisSize.min, children: [
            const Eyebrow('Phone ⇄ laptop · no cable'),
            const SizedBox(height: 14),
            RichText(
              text: const TextSpan(
                style: TextStyle(fontFamily: 'Inter', fontSize: 46, fontWeight: FontWeight.w800, height: 0.95, letterSpacing: -2.3, color: Colors.white),
                children: [TextSpan(text: 'Beam anything.\n'), TextSpan(text: 'Instantly.', style: TextStyle(color: XB.lime))],
              ),
            ),
            const SizedBox(height: 14),
            const Text('Movies, photos, folders and clipboard fly across your Wi-Fi or the phone’s own hotspot. No internet, no data bundle, no size limit.', style: XB.body),
            const SizedBox(height: 22),
            Wrap(spacing: 12, runSpacing: 12, children: [
              Btn('Connect a laptop', icon: Icons.wifi_tethering, onTap: () => Nav.go(XTab.connect)),
              Btn('Send to laptop', icon: Icons.north_rounded, kind: BtnKind.glass, onTap: () => Nav.go(XTab.send)),
            ]),
          ]),
        ),
      ]);
}
