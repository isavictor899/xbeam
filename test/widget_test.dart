import 'package:flutter_test/flutter_test.dart';
import 'package:xbeam/core/format.dart';

void main() {
  test('titles keep the release year apart from numbers in the name', () {
    final t = prettyTitle('Blade Runner 2049 (2017) 4K HDR.mp4');
    expect(t.title, 'Blade Runner 2049');
    expect(t.year, '2017');
  });
  test('camera clips keep their file name', () {
    expect(prettyTitle('VID_20241105_183022.mp4').title, 'VID_20241105_183022');
  });
  test('sizes', () {
    expect(fmtBytes(1536), '1.5 KB');
    expect(speedParts(32 * 1024 * 1024), ['32.0', 'MB/s']);
  });
}
