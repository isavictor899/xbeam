import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:video_player/video_player.dart';

import '../../core/format.dart';
import '../../core/native.dart';
import '../../core/store.dart';
import '../kit.dart';

/// Opens anything from the library: videos/music in the native player (ExoPlayer, so MKV works),
/// photos in a swipeable zoom viewer.
Future<void> openItem(BuildContext context, MediaItem item) async {
  if (item.isVideo || item.isAudio) {
    await Navigator.of(context).push(_fade(PlayerScreen(item)));
  } else if (item.isImage) {
    final images = Store.i.library.value.items.where((x) => x.isImage).toList();
    final start = images.indexWhere((x) => x.id == item.id);
    await Navigator.of(context).push(_fade(ImageViewer(images.isEmpty ? [item] : images, start < 0 ? 0 : start)));
  } else {
    Toasts.show(prettyTitle(item.name).title, body: 'Open it from the Files app on your phone.', icon: kindIcon(item.kind));
  }
}

PageRoute<void> _fade(Widget page) => PageRouteBuilder<void>(
      transitionDuration: const Duration(milliseconds: 220),
      reverseTransitionDuration: const Duration(milliseconds: 180),
      pageBuilder: (_, __, ___) => page,
      transitionsBuilder: (_, a, __, child) => FadeTransition(opacity: CurvedAnimation(parent: a, curve: Curves.easeOut), child: child),
    );

// ---------------------------------------------------------------- video & audio

class PlayerScreen extends StatefulWidget {
  final MediaItem item;
  const PlayerScreen(this.item, {super.key});
  @override
  State<PlayerScreen> createState() => _PlayerScreenState();
}

class _PlayerScreenState extends State<PlayerScreen> {
  late final VideoPlayerController _c;
  bool _ready = false;
  bool _chrome = true;
  String? _error;
  Timer? _hide, _save;
  bool _counted = false;
  bool _ended = false;

  MediaItem get item => widget.item;

  @override
  void initState() {
    super.initState();
    _c = VideoPlayerController.networkUrl(Uri.parse(Store.i.fileUrl(item.id)), httpHeaders: Store.i.headers);
    _c.addListener(_onTick);
    _c.initialize().then((_) async {
      final saved = Store.i.library.value.progress[item.id];
      if (saved != null && saved.pos < _c.value.duration.inSeconds - 10) {
        await _c.seekTo(Duration(milliseconds: (saved.pos * 1000).round()));
      }
      await _c.play();
      if (mounted) setState(() => _ready = true);
      _wake();
    }).catchError((Object e) {
      if (mounted) setState(() => _error = 'This file can’t be played here. ($e)');
    });
    _save = Timer.periodic(const Duration(seconds: 5), (_) => _saveProgress());
    if (item.isVideo) {
      Native.call<bool>('keepScreenOn', {'on': true});
      SystemChrome.setEnabledSystemUIMode(SystemUiMode.immersiveSticky);
      SystemChrome.setPreferredOrientations([]);
    }
  }

  void _onTick() {
    final v = _c.value;
    if (v.isPlaying && !_counted) {
      _counted = true;
      Store.i.post('plays/${Uri.encodeComponent(item.id)}').catchError((_) => null);
    }
    if (_ready && !_ended && v.duration > Duration.zero && v.position >= v.duration - const Duration(milliseconds: 400) && !v.isPlaying) {
      _ended = true;
      _saveProgress();
      _playNext();
    }
  }

  void _playNext() {
    final lib = Store.i.library.value;
    final next = lib.upNext.map((id) => lib.byId[id]).whereType<MediaItem>().where((x) => x.id != item.id && x.isVideo).firstOrNull;
    if (next == null || !item.isVideo) return;
    Toasts.show('Up Next', body: prettyTitle(next.name).title, icon: Icons.skip_next_rounded);
    Timer(const Duration(milliseconds: 2200), () {
      if (mounted) Navigator.of(context).pushReplacement(_fade(PlayerScreen(next)));
    });
  }

  void _saveProgress() {
    final v = _c.value;
    if (!v.isInitialized || v.duration == Duration.zero) return;
    final pos = v.position.inMilliseconds / 1000, dur = v.duration.inMilliseconds / 1000;
    Store.i.saveProgress(item.id, pos, dur);
  }

  void _wake() {
    setState(() => _chrome = true);
    _hide?.cancel();
    _hide = Timer(const Duration(milliseconds: 2800), () {
      if (mounted && _c.value.isPlaying) setState(() => _chrome = false);
    });
  }

  @override
  void dispose() {
    _saveProgress();
    _hide?.cancel();
    _save?.cancel();
    _c.removeListener(_onTick);
    _c.dispose();
    if (item.isVideo) {
      Native.call<bool>('keepScreenOn', {'on': false});
      SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
      SystemChrome.setPreferredOrientations([DeviceOrientation.portraitUp]);
    }
    Store.i.loadLibrary();
    super.dispose();
  }

  void _seekBy(int seconds) {
    final v = _c.value;
    var p = v.position + Duration(seconds: seconds);
    if (p < Duration.zero) p = Duration.zero;
    if (p > v.duration) p = v.duration;
    _c.seekTo(p);
    _wake();
  }

  @override
  Widget build(BuildContext context) {
    final t = prettyTitle(item.name);
    final inUp = Store.i.library.value.upNext.contains(item.id);
    return Scaffold(
      backgroundColor: Colors.black,
      body: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: () => _chrome ? setState(() => _chrome = false) : _wake(),
        onDoubleTapDown: (d) => _seekBy(d.localPosition.dx < MediaQuery.sizeOf(context).width / 2 ? -10 : 10),
        child: Stack(fit: StackFit.expand, children: [
          if (item.isVideo)
            Center(
              child: _ready ? AspectRatio(aspectRatio: _c.value.aspectRatio, child: VideoPlayer(_c)) : const SizedBox(),
            )
          else
            _AudioStage(title: t.title, sub: item.relPath),
          if (!_ready && _error == null) const Center(child: SizedBox(width: 34, height: 34, child: CircularProgressIndicator(strokeWidth: 2.5, color: XB.lime))),
          if (_error != null)
            Center(child: Padding(padding: const EdgeInsets.all(30), child: Text(_error!, textAlign: TextAlign.center, style: XB.body))),
          IgnorePointer(
            ignoring: !_chrome,
            child: AnimatedOpacity(
              opacity: _chrome ? 1 : 0,
              duration: const Duration(milliseconds: 220),
              child: Stack(fit: StackFit.expand, children: [
                const DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      stops: [0, 0.22, 0.7, 1],
                      colors: [Color(0xB3000000), Color(0x00000000), Color(0x00000000), Color(0xCC000000)],
                    ),
                  ),
                ),
                SafeArea(
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
                    child: Column(children: [
                      Row(children: [
                        RoundBtn(Icons.arrow_back_rounded, size: 42, onTap: () => Navigator.of(context).maybePop()),
                        const SizedBox(width: 12),
                        Expanded(child: Text(t.title, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 17, fontWeight: FontWeight.w700))),
                        Btn(inUp ? 'In Up Next' : 'Up Next', icon: inUp ? Icons.check_rounded : Icons.add_rounded, kind: BtnKind.glass, small: true, onTap: () async {
                          await Store.i.toggleUpNext(item);
                          if (mounted) setState(() {});
                        }),
                      ]),
                      const Spacer(),
                      if (_ready)
                        ValueListenableBuilder<VideoPlayerValue>(
                          valueListenable: _c,
                          builder: (_, v, __) => Row(mainAxisAlignment: MainAxisAlignment.center, children: [
                            RoundBtn(Icons.replay_10_rounded, size: 52, onTap: () => _seekBy(-10)),
                            const SizedBox(width: 26),
                            Pressable(
                              onTap: () {
                                v.isPlaying ? _c.pause() : _c.play();
                                _wake();
                              },
                              child: Container(
                                width: 76,
                                height: 76,
                                decoration: const BoxDecoration(color: Colors.white, shape: BoxShape.circle),
                                child: Icon(v.isPlaying ? Icons.pause_rounded : Icons.play_arrow_rounded, size: 44, color: Colors.black),
                              ),
                            ),
                            const SizedBox(width: 26),
                            RoundBtn(Icons.forward_10_rounded, size: 52, onTap: () => _seekBy(10)),
                          ]),
                        ),
                      const Spacer(),
                      if (_ready) _SeekBar(_c, onInteract: _wake),
                    ]),
                  ),
                ),
              ]),
            ),
          ),
        ]),
      ),
    );
  }
}

class _SeekBar extends StatefulWidget {
  final VideoPlayerController c;
  final VoidCallback onInteract;
  const _SeekBar(this.c, {required this.onInteract});
  @override
  State<_SeekBar> createState() => _SeekBarState();
}

class _SeekBarState extends State<_SeekBar> {
  double? _drag;
  @override
  Widget build(BuildContext context) => ValueListenableBuilder<VideoPlayerValue>(
        valueListenable: widget.c,
        builder: (_, v, __) {
          final total = v.duration.inMilliseconds.toDouble();
          final pos = _drag ?? v.position.inMilliseconds.toDouble();
          final buffered = v.buffered.isEmpty ? 0.0 : v.buffered.last.end.inMilliseconds.toDouble();
          return Column(mainAxisSize: MainAxisSize.min, children: [
            SliderTheme(
              data: SliderTheme.of(context).copyWith(
                trackHeight: 4,
                activeTrackColor: XB.lime,
                inactiveTrackColor: const Color(0x33FFFFFF),
                secondaryActiveTrackColor: const Color(0x66FFFFFF),
                thumbColor: Colors.white,
                overlayColor: const Color(0x33C8FF00),
                thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 7),
              ),
              child: Slider(
                value: total <= 0 ? 0 : pos.clamp(0, total),
                secondaryTrackValue: total <= 0 ? 0 : buffered.clamp(0, total),
                max: total <= 0 ? 1 : total,
                onChangeStart: (_) => widget.onInteract(),
                onChanged: (x) => setState(() => _drag = x),
                onChangeEnd: (x) {
                  widget.c.seekTo(Duration(milliseconds: x.round()));
                  setState(() => _drag = null);
                  widget.onInteract();
                },
              ),
            ),
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 22),
              child: Row(children: [
                Text(fmtClock(Duration(milliseconds: pos.round())), style: XB.small),
                const Spacer(),
                Text('-${fmtClock(v.duration - Duration(milliseconds: pos.round()))}', style: XB.small),
              ]),
            ),
          ]);
        },
      );
}

class _AudioStage extends StatelessWidget {
  final String title, sub;
  const _AudioStage({required this.title, required this.sub});
  @override
  Widget build(BuildContext context) => Center(
        child: Column(mainAxisSize: MainAxisSize.min, children: [
          Container(
            width: 260,
            height: 260,
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(30),
              gradient: const RadialGradient(center: Alignment(-0.4, -0.4), radius: 1.2, colors: [XB.lime, XB.emerald, Color(0xFF10140B)], stops: [0, 0.5, 1]),
              boxShadow: const [BoxShadow(color: Color(0x2EC8FF00), blurRadius: 80, offset: Offset(0, 30))],
            ),
            child: const Icon(Icons.music_note_rounded, size: 90, color: Colors.black),
          ),
          const SizedBox(height: 28),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 30),
            child: Text(title, textAlign: TextAlign.center, style: const TextStyle(fontSize: 24, fontWeight: FontWeight.w800, letterSpacing: -0.8)),
          ),
          const SizedBox(height: 6),
          Text(sub.isEmpty ? 'On your phone' : sub, style: XB.small),
        ]),
      );
}

// ---------------------------------------------------------------- photos

class ImageViewer extends StatefulWidget {
  final List<MediaItem> images;
  final int start;
  const ImageViewer(this.images, this.start, {super.key});
  @override
  State<ImageViewer> createState() => _ImageViewerState();
}

class _ImageViewerState extends State<ImageViewer> {
  late final PageController _pc = PageController(initialPage: widget.start);
  late int _i = widget.start;
  bool _chrome = true;

  @override
  void dispose() {
    _pc.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final w = MediaQuery.sizeOf(context).width;
    final dpr = MediaQuery.devicePixelRatioOf(context);
    return Scaffold(
      backgroundColor: Colors.black,
      body: Stack(children: [
        PageView.builder(
          controller: _pc,
          itemCount: widget.images.length,
          onPageChanged: (i) => setState(() => _i = i),
          itemBuilder: (_, i) => GestureDetector(
            onTap: () => setState(() => _chrome = !_chrome),
            child: InteractiveViewer(
              maxScale: 5,
              child: Center(
                child: Image.network(
                  Store.i.fileUrl(widget.images[i].id),
                  headers: Store.i.headers,
                  fit: BoxFit.contain,
                  cacheWidth: (w * dpr * 1.5).round(),
                  gaplessPlayback: true,
                  loadingBuilder: (_, child, p) => p == null
                      ? child
                      : Stack(alignment: Alignment.center, children: [
                          NetThumb(id: widget.images[i].id, w: 640, h: 640, displayWidth: w, fallback: const SizedBox()),
                          const SizedBox(width: 30, height: 30, child: CircularProgressIndicator(strokeWidth: 2.5, color: XB.lime)),
                        ]),
                  errorBuilder: (_, __, ___) => const Icon(Icons.broken_image_outlined, color: XB.faint, size: 48),
                ),
              ),
            ),
          ),
        ),
        AnimatedOpacity(
          opacity: _chrome ? 1 : 0,
          duration: const Duration(milliseconds: 200),
          child: Container(
            padding: EdgeInsets.fromLTRB(14, MediaQuery.paddingOf(context).top + 8, 14, 30),
            decoration: const BoxDecoration(gradient: LinearGradient(begin: Alignment.topCenter, end: Alignment.bottomCenter, colors: [Color(0xB3000000), Color(0x00000000)])),
            child: Row(children: [
              RoundBtn(Icons.arrow_back_rounded, size: 42, onTap: () => Navigator.of(context).maybePop()),
              const SizedBox(width: 12),
              Expanded(
                child: Text(prettyTitle(widget.images[_i].name).title, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w700)),
              ),
              Text('${_i + 1} / ${widget.images.length}', style: XB.small),
            ]),
          ),
        ),
      ]),
    );
  }
}
