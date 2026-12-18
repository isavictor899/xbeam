// Formatting helpers shared by every screen (ported from the web UI so both look the same).

String fmtBytes(num n, [int digits = 1]) {
  if (n <= 0) return '0 B';
  const u = ['B', 'KB', 'MB', 'GB', 'TB'];
  var v = n.toDouble();
  var i = 0;
  while (v >= 1024 && i < u.length - 1) {
    v /= 1024;
    i++;
  }
  return '${v.toStringAsFixed(i == 0 ? 0 : v >= 100 ? 0 : digits)} ${u[i]}';
}

/// [number, unit] for big speed readouts.
List<String> speedParts(num bps) {
  final mb = bps / (1024 * 1024);
  if (mb >= 1) return [mb >= 100 ? mb.toStringAsFixed(0) : mb.toStringAsFixed(1), 'MB/s'];
  return [(bps / 1024).toStringAsFixed(0), 'KB/s'];
}

String fmtSpeed(num bps) => speedParts(bps).join(' ');

String fmtDuration(num ms) {
  if (ms <= 0) return '';
  final s = (ms / 1000).round();
  final h = s ~/ 3600, m = (s % 3600) ~/ 60;
  if (h > 0) return '${h}h ${m}m';
  if (m > 0) return '$m min';
  return '${s}s';
}

String fmtClock(Duration d) {
  final h = d.inHours, m = d.inMinutes % 60, s = d.inSeconds % 60;
  String two(int x) => x.toString().padLeft(2, '0');
  return h > 0 ? '$h:${two(m)}:${two(s)}' : '$m:${two(s)}';
}

String fmtEta(double sec) {
  if (!sec.isFinite || sec <= 0) return '';
  if (sec < 60) return '${sec.ceil()}s left';
  final m = sec ~/ 60, s = (sec % 60).round();
  if (m < 60) return '$m:${s.toString().padLeft(2, '0')} left';
  return '${m ~/ 60}h ${m % 60}m left';
}

String fmtAgo(int t) {
  final d = (DateTime.now().millisecondsSinceEpoch - t) / 1000;
  if (d < 60) return 'just now';
  if (d < 3600) return '${d ~/ 60} min ago';
  if (d < 86400) return '${d ~/ 3600} h ago';
  final days = d ~/ 86400;
  if (days < 30) return '$days day${days > 1 ? 's' : ''} ago';
  final dt = DateTime.fromMillisecondsSinceEpoch(t);
  return '${dt.day}/${dt.month}/${dt.year}';
}

final _junk = RegExp(
    r'\b(2160p|1080p|720p|480p|4k|uhd|hdr10\+?|hdr|dv|dovi|dolby ?vision|atmos|ddp?5\.1|dd\+?|aac(2\.0)?|ac3|dts(-hd)?|truehd|x26[45]|h\.?26[45]|hevc|avc|10bit|8bit|web-?dl|webrip|bluray|blu-ray|brrip|bdrip|hdrip|dvdrip|remux|proper|repack|extended|yify|yts|rarbg|amzn|nf|dsnp|hmax|atvp|multi|subs?|esub)\b.*$',
    caseSensitive: false);
final _camera = RegExp(r'^(?:VID|PXL|IMG|MOV|MVIMG|video|Screenrecorder|Screen_Recording)?[_-]?20\d{6}', caseSensitive: false);
final _ext = RegExp(r'\.[a-z0-9]{2,5}$', caseSensitive: false);

class NiceTitle {
  final String title, year;
  const NiceTitle(this.title, this.year);
}

/// "The.Matrix.1999.1080p.BluRay.x264.mkv" → The Matrix (1999). Camera clips keep their file name.
NiceTitle prettyTitle(String name) {
  if (_camera.hasMatch(name)) return NiceTitle(name.replaceFirst(_ext, ''), '');
  var base = name.replaceFirst(_ext, '');
  base = base.replaceAll(RegExp(r'[._]+'), ' ').replaceAll(RegExp(r'\s*\[[^\]]*\]\s*'), ' ').replaceAll(RegExp(r'\s+'), ' ').trim();
  var year = '';
  final years = RegExp(r'(?:^|[\s(])((?:19|20)\d{2})(?=[\s)]|$)').allMatches(base).toList();
  if (years.isNotEmpty && years.last.start > 0) {
    year = years.last.group(1)!;
    base = base.substring(0, years.last.start);
  }
  base = base.replaceFirst(_junk, '').replaceFirst(RegExp(r'[-\s(]+$'), '').trim();
  return NiceTitle(base.isEmpty ? name : base, year);
}

/// 4K, HDR, Dolby Vision, Atmos… from the file name and size info.
List<String> mediaPills(String name, int width, int height) {
  final n = name.toLowerCase();
  final p = <String>[];
  if (width >= 3800 || RegExp(r'2160p|\b4k\b|uhd').hasMatch(n)) {
    p.add('4K');
  } else if (width >= 1900 || n.contains('1080p')) {
    p.add('HD');
  } else if (width >= 1200 || n.contains('720p')) {
    p.add('720p');
  }
  if (RegExp(r'\b(dv|dovi|dolby.?vision)\b').hasMatch(n)) {
    p.add('Dolby Vision');
  } else if (n.contains('hdr')) {
    p.add('HDR');
  }
  if (n.contains('atmos')) {
    p.add('Dolby Atmos');
  } else if (RegExp(r'(^|[^0-9])5\.1([^0-9]|$)|ddp|dts|truehd').hasMatch(n)) {
    p.add('5.1');
  }
  if (RegExp(r'x265|hevc|h\.?265').hasMatch(n)) p.add('HEVC');
  if (p.isEmpty && height > 0) p.add('${height}p');
  return p;
}

/// Stable lime → emerald hue for names (avatars, fallback poster tones).
double hueOf(String s) {
  var x = 0;
  for (final c in s.codeUnits) {
    x = (x * 31 + c) & 0x7fffffff;
  }
  return 60.0 + (x % 120);
}

String initials(String name) {
  final parts = name.replaceAll(RegExp(r'[^A-Za-z0-9 ]'), ' ').trim().split(RegExp(r'\s+'));
  if (parts.isEmpty || parts.first.isEmpty) return '?';
  return (parts.first[0] + (parts.length > 1 && parts[1].isNotEmpty ? parts[1][0] : '')).toUpperCase();
}
