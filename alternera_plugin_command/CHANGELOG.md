# Changelog

## 0.9.6 (2026-12-25)

A Command step's answer body is scrubbed of the secrets its host's entry
lists (`alternera_plugin_hosts` 0.9.6), as its trace, headers and errors
were: a secret of at least 8 bytes in it is answered as its reference.

## 0.9.5 (2026-12-20)

A command host's program starts from an allowlist of the proxy's
environment (`alternera_plugin_hosts` 0.9.5): an entry lists any further
variable its program reads in `inherit_env`, which `host_spec/1` passes on.

## 0.9.4 (2026-12-18)

No changes of its own: released with `alternera_plugin_camel` 0.9.4,
which fixes its host's guard for written routes.

## 0.9.3 (2026-12-10)

- `installation_schema/0`: the command hosts as the installation's
  settings file gives them (`alternera_plugin_command: hosts: [...]`),
  `executable`, `args` and `cd` beside the fields every host takes (`env`
  and `secret_env` among them).
- An entry's `env` and `secret_env` may be maps of names to values.
- Requires `alternera_plugin_sdk` ~> 0.10.2 and `alternera_plugin_hosts`
  0.9.3.

## 0.9.2 (2026-12-10)

Requires `alternera_plugin_hosts` 0.9.2, whose step fixes a regression of
0.9.1 in the Command step: an input row whose value is empty text, as the
editor's Add appends it, saves again instead of failing "value or from is
required".
