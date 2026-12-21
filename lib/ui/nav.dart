import 'package:flutter/foundation.dart';

enum XTab { home, library, files, send, activity, connect }

/// App-wide navigation state (which tab, which library filter).
class Nav {
  static final tab = ValueNotifier<XTab>(XTab.home);
  static final libraryKind = ValueNotifier<String>('all');

  static void go(XTab t, {String? kind}) {
    if (kind != null) libraryKind.value = kind;
    tab.value = t;
  }
}
