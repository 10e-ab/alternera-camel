# Changelog

## 0.9.2 (2026-12-10)

Requires `alternera_plugin_hosts` 0.9.2, whose step fixes a regression of
0.9.1 in the Command step: an input row whose value is empty text, as the
editor's Add appends it, saves again instead of failing "value or from is
required".
