# Changelog

## 0.9.2 (2026-12-10)

Requires `alternera_plugin_hosts` 0.9.2, whose step fixes two regressions
of 0.9.1 in the Camel step:

- Saving a step whose written route definition is blank says "definition
  is empty: write the routes, or call one on the host" again, not
  "Definition must match \S".
- The rows the editor's Add and Add the n missing append, each with an
  empty value, save as they are. An empty value is sent as empty text, or
  left out when the row has Leave out when empty.
