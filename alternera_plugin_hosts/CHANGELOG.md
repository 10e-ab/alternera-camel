# Changelog

## 0.9.4 (2026-12-18)

No changes of its own: released with `alternera_plugin_camel` 0.9.4,
which fixes its host's guard for written routes.

## 0.9.3 (2026-12-10)

Hosts come from the installation's settings file.

- `PluginHosts.hosts_schema/1`: the installation schema of a kind's hosts
  (`hosts`, a list of entries: `name`, `tenant`, `pool`, `protocol`,
  `variables`, `reload`, `log_path`, `host_opts`, and the kind's own
  fields), which the proxy checks the file against before it starts
  (`Alternera.Plugin.Installation`, SDK 0.10.2). `problem/1` still checks
  what one field cannot say.
- `env` and `secret_env` (credentials, masked wherever the settings are
  shown) are fields every host takes; `problem/1` refuses a value that is
  not text, a number or a boolean.
- `host_env/1` and `host_opts/1` read an entry's `env`, `secret_env` and `host_opts`
  whether Elixir config gave a list or the file a map.
- `Host.tunables/0`: the keys `host_opts` may set.
- Requires `alternera_plugin_sdk` ~> 0.10.2.

## 0.9.2 (2026-12-10)

Fixes two regressions of 0.9.1 in the step that the Camel and Command
plugins run (`Alternera.PluginHosts.Step`).

- A blank written `definition` is refused as "definition is empty: write
  the routes, or call one on the host", as before 0.9.1, not with the
  schema's pattern error ("must match \S"). The step's `settings_opts`
  hook checks it now, and a stored blank document still refuses a load.
- An input row whose `value` is empty text saves again. The step editor's
  Add and Add the n missing append such rows; 0.9.1 refused them ("value
  or from is required") until each had a value typed in. A row still
  needs a `value` or a `from` key, and no more than one of them.
