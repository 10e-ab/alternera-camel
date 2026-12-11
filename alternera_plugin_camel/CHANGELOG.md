# Changelog

## 0.9.3 (2026-12-10)

- `installation_schema/0`: the Camel hosts as the installation's settings
  file gives them (`alternera_plugin_camel: hosts: [...]`), each entry's
  Camel fields (`root`, `routes`, `properties`, `classpath`, `java`,
  `jvm_args`, `native`, `debug_ops`, `written_routes`) beside the
  ones every host takes (`PluginHosts.hosts_schema/1`).
- An entry's `env` and `secret_env` may be maps of names to values.
- Requires `alternera_plugin_sdk` ~> 0.10.2 and `alternera_plugin_hosts`
  0.9.3.

## 0.9.2 (2026-12-10)

Requires `alternera_plugin_hosts` 0.9.2, whose step fixes two regressions
of 0.9.1 in the Camel step:

- Saving a step whose written route definition is blank says "definition
  is empty: write the routes, or call one on the host" again, not
  "Definition must match \S".
- The rows the editor's Add and Add the n missing append, each with an
  empty value, save as they are. An empty value is sent as empty text, or
  left out when the row has Leave out when empty.
