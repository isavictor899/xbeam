import 'dart:async';
import 'dart:math' as math;
import 'dart:ui' as ui;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../core/format.dart';
import '../core/store.dart';

/// Enora palette: obsidian + electric lime.
class XB {
  static const bg0 = Color(0xFF000000);
  static const bg1 = Color(0xFF0B0D0A);
  static const card = Color(0xFF121410);
  static const lime = Color(0xFFC8FF00);
  static const emerald = Color(0xFF2EE59D);
  static const danger = Color(0xFFFF5D5D);
  static const amber = Color(0xFFFFC94D);
  static const text = Color(0xFFFFFFFF);
  static const muted = Color(0xA6FFFFFF); // 65%
  static const faint = Color(0x66FFFFFF); // 40%
  static const hair = Color(0x14FFFFFF);
  static const border = Color(0x26FFFFFF); // 15%
  static const glass = Color(0x6B1E211C);
  static const glassSolid = Color(0xEB1A1C17);

  static const fast = Duration(milliseconds: 180);
  static const med = Duration(milliseconds: 300);
  static const ease = Cubic(0.25, 1, 0.5, 1);

  static TextStyle h1(BuildContext c) => const TextStyle(fontSize: 38, fontWeight: FontWeight.w800, letterSpacing: -1.7, height: 1.0, color: text);
  static const h2 = TextStyle(fontSize: 21, fontWeight: FontWeight.w700, letterSpacing: -0.5, color: text);
  static const body = TextStyle(fontSize: 15, height: 1.5, color: muted);
  static const small = TextStyle(fontSize: 12.5, color: muted, fontWeight: FontWeight.w500);
  static const eyebrow = TextStyle(fontSize: 11.5, fontWeight: FontWeight.w700, letterSpacing: 2.0, color: muted);
}

ThemeData xbTheme() {
  final base = ThemeData(brightness: Brightness.dark, useMaterial3: true, fontFamily: 'Inter');
  return base.copyWith(
    scaffoldBackgroundColor: XB.bg0,
    // pure white text: Material 3's default dark onSurface has a purple tint
    textTheme: base.textTheme.apply(bodyColor: Colors.white, displayColor: Colors.white, fontFamily: 'Inter'),
    iconTheme: const IconThemeData(color: Colors.white),
    colorScheme: const ColorScheme.dark(primary: XB.lime, secondary: XB.emerald, surface: XB.bg1, onPrimary: XB.bg1, onSurface: Colors.white),
    splashFactory: NoSplash.splashFactory,
    highlightColor: Colors.transparent,
    textSelectionTheme: const TextSelectionThemeData(cursorColor: XB.lime, selectionColor: Color(0x55C8FF00), selectionHandleColor: XB.lime),
  );
}

// ---------------------------------------------------------------- glass

/// Frosted panel. In fast mode (default on phones) it's solid tinted glass: same look,
/// no per-frame blur of everything behind it.
class Glass extends StatelessWidget {
  final Widget child;
  final double radius;
  final EdgeInsetsGeometry padding;
  final bool pill;
  const Glass({super.key, required this.child, this.radius = 22, this.padding = const EdgeInsets.all(20), this.pill = false});

  @override
  Widget build(BuildContext context) {
    final r = BorderRadius.circular(pill ? 999 : radius);
    return ValueListenableBuilder<bool>(
      valueListenable: Store.i.lite,
      builder: (context, lite, _) {
        final box = Container(
          padding: padding,
          decoration: BoxDecoration(
            borderRadius: r,
            color: lite ? null : XB.glass,
            gradient: lite ? const LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, colors: [Color(0xEB22251F), Color(0xF0141612)]) : null,
            border: Border.all(color: XB.border),
          ),
          child: child,
        );
        if (lite) return box;
        return ClipRRect(
          borderRadius: r,
          child: BackdropFilter(filter: ui.ImageFilter.blur(sigmaX: 24, sigmaY: 24), child: box),
        );
      },
    );
  }
}

// ---------------------------------------------------------------- press feedback

/// Shrinks a touch on press (instant), springs back on release. Every tappable card/button uses it.
class Pressable extends StatefulWidget {
  final Widget child;
  final VoidCallback? onTap;
  final double scale;
  const Pressable({super.key, required this.child, this.onTap, this.scale = 0.96});
  @override
  State<Pressable> createState() => _PressableState();
}

class _PressableState extends State<Pressable> {
  bool _down = false;
  void _set(bool v) {
    if (_down != v) setState(() => _down = v);
  }

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTapDown: (_) => _set(true),
      onTapUp: (_) => _set(false),
      onTapCancel: () => _set(false),
      onTap: widget.onTap == null
          ? null
          : () {
              HapticFeedback.selectionClick();
              widget.onTap!();
            },
      child: AnimatedScale(
        scale: _down ? widget.scale : 1,
        duration: _down ? const Duration(milliseconds: 70) : const Duration(milliseconds: 260),
        curve: _down ? Curves.easeOut : XB.ease,
        child: widget.child,
      ),
    );
  }
}

// ---------------------------------------------------------------- buttons, pills

enum BtnKind { primary, lime, glass, danger }

class Btn extends StatelessWidget {
  final String label;
  final IconData? icon;
  final VoidCallback? onTap;
  final BtnKind kind;
  final bool small;
  const Btn(this.label, {super.key, this.icon, this.onTap, this.kind = BtnKind.primary, this.small = false});

  @override
  Widget build(BuildContext context) {
    final fg = switch (kind) { BtnKind.primary => Colors.black, BtnKind.lime => XB.bg1, BtnKind.glass => Colors.white, BtnKind.danger => XB.danger };
    final bg = switch (kind) { BtnKind.primary => Colors.white, BtnKind.lime => XB.lime, BtnKind.glass => const Color(0x24FFFFFF), BtnKind.danger => const Color(0x24FFFFFF) };
    return Opacity(
      opacity: onTap == null ? 0.45 : 1,
      child: Pressable(
        onTap: onTap,
        scale: 0.95,
        child: Container(
          height: small ? 40 : 50,
          padding: EdgeInsets.symmetric(horizontal: small ? 16 : 22),
          decoration: BoxDecoration(
            color: bg,
            borderRadius: BorderRadius.circular(999),
            border: kind == BtnKind.glass || kind == BtnKind.danger ? Border.all(color: XB.border) : null,
            boxShadow: kind == BtnKind.lime ? const [BoxShadow(color: Color(0x38C8FF00), blurRadius: 24, offset: Offset(0, 8))] : null,
          ),
          child: Row(mainAxisSize: MainAxisSize.min, children: [
            if (icon != null) ...[Icon(icon, size: small ? 17 : 20, color: fg), const SizedBox(width: 8)],
            Text(label, style: TextStyle(color: fg, fontWeight: FontWeight.w700, fontSize: small ? 14 : 15.5, letterSpacing: -0.2)),
          ]),
        ),
      ),
    );
  }
}

class RoundBtn extends StatelessWidget {
  final IconData icon;
  final VoidCallback? onTap;
  final double size;
  final Color? color;
  const RoundBtn(this.icon, {super.key, this.onTap, this.size = 44, this.color});
  @override
  Widget build(BuildContext context) => Pressable(
        onTap: onTap,
        scale: 0.9,
        child: Container(
          width: size,
          height: size,
          decoration: BoxDecoration(color: const Color(0x24FFFFFF), shape: BoxShape.circle, border: Border.all(color: XB.border)),
          child: Icon(icon, size: size * 0.45, color: color ?? Colors.white),
        ),
      );
}

class Pill extends StatelessWidget {
  final String text;
  final bool lime, outline, highlight;
  const Pill(this.text, {super.key, this.lime = false, this.outline = false, this.highlight = false});
  @override
  Widget build(BuildContext context) => Container(
        padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 4),
        decoration: BoxDecoration(
          color: lime ? XB.lime : highlight ? Colors.white : outline ? Colors.transparent : const Color(0x80000000),
          borderRadius: BorderRadius.circular(7),
          border: lime || highlight ? null : Border.all(color: const Color(0x33FFFFFF)),
        ),
        child: Text(text,
            style: TextStyle(fontSize: 11.5, fontWeight: FontWeight.w700, letterSpacing: 0.3, color: lime || highlight ? XB.bg1 : const Color(0xDBFFFFFF))),
      );
}

class Eyebrow extends StatelessWidget {
  final String text;
  final Widget? lead;
  const Eyebrow(this.text, {super.key, this.lead});
  @override
  Widget build(BuildContext context) => Row(mainAxisSize: MainAxisSize.min, children: [
        lead ?? Container(width: 26, height: 2, decoration: BoxDecoration(color: XB.lime, borderRadius: BorderRadius.circular(2))),
        const SizedBox(width: 12),
        Text(text.toUpperCase(), style: XB.eyebrow),
      ]);
}

class PageHead extends StatelessWidget {
  final String eyebrow, title;
  final String? sub;
  const PageHead(this.eyebrow, this.title, {super.key, this.sub});
  @override
  Widget build(BuildContext context) => Padding(
        padding: const EdgeInsets.only(bottom: 22),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Eyebrow(eyebrow),
          const SizedBox(height: 12),
          Text(title, style: XB.h1(context)),
          if (sub != null) ...[const SizedBox(height: 10), Text(sub!, style: XB.body)],
        ]),
      );
}

class Avatar extends StatelessWidget {
  final String name;
  final double size;
  const Avatar(this.name, {super.key, this.size = 36});
  @override
  Widget build(BuildContext context) {
    final h = hueOf(name);
    return Container(
      width: size,
      height: size,
      alignment: Alignment.center,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        gradient: LinearGradient(colors: [HSLColor.fromAHSL(1, h, 1, 0.62).toColor(), HSLColor.fromAHSL(1, (h + 60) % 360, 0.85, 0.48).toColor()]),
        border: Border.all(color: const Color(0x1FFFFFFF), width: 2),
      ),
      child: Text(initials(name), style: TextStyle(fontSize: size * 0.36, fontWeight: FontWeight.w800, color: XB.bg1)),
    );
  }
}

// ---------------------------------------------------------------- progress ring

class Ring extends StatelessWidget {
  final double value;
  final double size;
  final bool label;
  const Ring(this.value, {super.key, this.size = 44, this.label = true});
  @override
  Widget build(BuildContext context) => SizedBox(
        width: size,
        height: size,
        child: CustomPaint(
          painter: _RingPainter(value),
          child: label ? Center(child: Text('${(value * 100).round()}', style: const TextStyle(fontSize: 11, fontWeight: FontWeight.w800))) : null,
        ),
      );
}

class _RingPainter extends CustomPainter {
  final double v;
  _RingPainter(this.v);
  @override
  void paint(Canvas canvas, Size s) {
    final stroke = s.width * 0.12;
    final rect = Offset(stroke / 2, stroke / 2) & Size(s.width - stroke, s.height - stroke);
    canvas.drawArc(rect, 0, math.pi * 2, false, Paint()..color = const Color(0x1FFFFFFF)..style = PaintingStyle.stroke..strokeWidth = stroke);
    canvas.drawArc(rect, -math.pi / 2, math.pi * 2 * v.clamp(0, 1), false,
        Paint()..color = XB.lime..style = PaintingStyle.stroke..strokeWidth = stroke..strokeCap = StrokeCap.round);
  }

  @override
  bool shouldRepaint(_RingPainter o) => o.v != v;
}

// ---------------------------------------------------------------- images from the phone's server

/// Thumbnail from X Beam's server, decoded at display size (big memory + speed win), with a fallback.
class NetThumb extends StatelessWidget {
  final String id;
  final int w, h;
  final double? displayWidth;
  final Widget fallback;
  const NetThumb({super.key, required this.id, required this.w, required this.h, this.displayWidth, required this.fallback});
  @override
  Widget build(BuildContext context) {
    final dpr = MediaQuery.devicePixelRatioOf(context);
    final cw = displayWidth == null ? null : (displayWidth! * dpr).round();
    return Image.network(
      Store.i.thumbUrl(id, w, h),
      headers: Store.i.headers,
      fit: BoxFit.cover,
      cacheWidth: cw,
      gaplessPlayback: true,
      filterQuality: FilterQuality.medium,
      frameBuilder: (context, child, frame, sync) => sync
          ? child
          : AnimatedOpacity(opacity: frame == null ? 0 : 1, duration: const Duration(milliseconds: 220), child: child),
      errorBuilder: (_, __, ___) => fallback,
    );
  }
}

IconData kindIcon(String kind) => switch (kind) {
      'video' => Icons.movie_outlined,
      'image' => Icons.image_outlined,
      'audio' => Icons.music_note_outlined,
      _ => Icons.insert_drive_file_outlined,
    };

// ---------------------------------------------------------------- toasts

class ToastData {
  final String title, body;
  final IconData icon;
  final Color tint;
  final String? action;
  final VoidCallback? onAction;
  final int id = DateTime.now().microsecondsSinceEpoch;
  ToastData(this.title, this.body, this.icon, this.tint, {this.action, this.onAction});
}

class Toasts {
  static final items = ValueNotifier<List<ToastData>>([]);
  static void show(String title, {String body = '', IconData icon = Icons.info_outline, Color tint = const Color(0x24FFFFFF), String? action, VoidCallback? onAction}) {
    final t = ToastData(title, body, icon, tint, action: action, onAction: onAction);
    items.value = [...items.value, t].reversed.take(3).toList().reversed.toList();
    Timer(Duration(milliseconds: action != null ? 8000 : 3800), () => dismiss(t));
  }

  static void ok(String title, [String body = '']) => show(title, body: body, icon: Icons.check_rounded, tint: XB.lime);
  static void err(String title, [String body = '']) => show(title, body: body, icon: Icons.error_outline, tint: XB.danger);
  static void dismiss(ToastData t) => items.value = items.value.where((x) => x != t).toList();
}

class ToastHost extends StatelessWidget {
  const ToastHost({super.key});
  @override
  Widget build(BuildContext context) {
    final bottom = MediaQuery.paddingOf(context).bottom + 90;
    return Positioned(
      left: 14,
      right: 14,
      bottom: bottom,
      child: ValueListenableBuilder<List<ToastData>>(
        valueListenable: Toasts.items,
        builder: (context, list, _) => Column(
          mainAxisSize: MainAxisSize.min,
          children: [for (final t in list) _ToastView(t, key: ValueKey(t.id))],
        ),
      ),
    );
  }
}

class _ToastView extends StatelessWidget {
  final ToastData t;
  const _ToastView(this.t, {super.key});
  @override
  Widget build(BuildContext context) {
    final onTint = t.tint == XB.lime || t.tint == XB.danger;
    return TweenAnimationBuilder<double>(
      tween: Tween(begin: 0, end: 1),
      duration: const Duration(milliseconds: 280),
      curve: XB.ease,
      builder: (_, v, child) => Opacity(opacity: v, child: Transform.translate(offset: Offset(0, (1 - v) * 16), child: child)),
      child: Padding(
        padding: const EdgeInsets.only(top: 8),
        child: GestureDetector(
          onTap: () => Toasts.dismiss(t),
          child: Container(
            padding: const EdgeInsets.fromLTRB(10, 10, 12, 10),
            decoration: BoxDecoration(
              color: const Color(0xF51A1C17),
              borderRadius: BorderRadius.circular(18),
              border: Border.all(color: XB.border),
              boxShadow: const [BoxShadow(color: Color(0x73000000), blurRadius: 30, offset: Offset(0, 10))],
            ),
            child: Row(children: [
              Container(
                width: 34,
                height: 34,
                decoration: BoxDecoration(color: t.tint, borderRadius: BorderRadius.circular(11)),
                child: Icon(t.icon, size: 18, color: onTint ? Colors.black : Colors.white),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisSize: MainAxisSize.min, children: [
                  Text(t.title, style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 14)),
                  if (t.body.isNotEmpty) Text(t.body, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: XB.muted, fontSize: 13)),
                ]),
              ),
              if (t.action != null)
                Btn(t.action!, kind: BtnKind.glass, small: true, onTap: () {
                  t.onAction?.call();
                  Toasts.dismiss(t);
                }),
            ]),
          ),
        ),
      ),
    );
  }
}

/// Lime check burst when something finishes arriving.
class Burst {
  static void show(BuildContext context) {
    final overlay = Overlay.maybeOf(context);
    if (overlay == null) return;
    late OverlayEntry e;
    e = OverlayEntry(builder: (_) => const IgnorePointer(child: _BurstView()));
    overlay.insert(e);
    Timer(const Duration(milliseconds: 1300), e.remove);
  }
}

class _BurstView extends StatelessWidget {
  const _BurstView();
  @override
  Widget build(BuildContext context) => Center(
        child: TweenAnimationBuilder<double>(
          tween: Tween(begin: 0, end: 1),
          duration: const Duration(milliseconds: 1200),
          builder: (_, t, __) {
            final pop = t < 0.25 ? Curves.easeOutBack.transform(t / 0.25) : 1.0;
            final fade = t > 0.75 ? 1 - (t - 0.75) / 0.25 : 1.0;
            return Opacity(
              opacity: fade.clamp(0, 1),
              child: Stack(alignment: Alignment.center, children: [
                Container(
                  width: 120 + t * 260,
                  height: 120 + t * 260,
                  decoration: BoxDecoration(shape: BoxShape.circle, border: Border.all(color: XB.lime.withAlpha(((1 - t) * 255).round()), width: 2)),
                ),
                Transform.scale(
                  scale: pop,
                  child: Container(
                    width: 120,
                    height: 120,
                    decoration: const BoxDecoration(color: XB.lime, shape: BoxShape.circle, boxShadow: [BoxShadow(color: Color(0x73C8FF00), blurRadius: 60)]),
                    child: const Icon(Icons.check_rounded, size: 62, color: Colors.black),
                  ),
                ),
              ]),
            );
          },
        ),
      );
}

/// Section title row for swimlanes and panels.
class SectionTitle extends StatelessWidget {
  final String title;
  final String? action;
  final VoidCallback? onAction;
  final EdgeInsetsGeometry padding;
  const SectionTitle(this.title, {super.key, this.action, this.onAction, this.padding = EdgeInsets.zero});
  @override
  Widget build(BuildContext context) => Padding(
        padding: padding,
        child: Row(crossAxisAlignment: CrossAxisAlignment.end, children: [
          Expanded(child: Text(title, style: XB.h2)),
          if (action != null)
            GestureDetector(onTap: onAction, child: Text(action!, style: const TextStyle(color: XB.muted, fontWeight: FontWeight.w600, fontSize: 14))),
        ]),
      );
}
