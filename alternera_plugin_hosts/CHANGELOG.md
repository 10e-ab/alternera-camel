# Changelog

## 0.9.6 (2026-12-25)

- `PluginHosts.Step` scrubs the answer's body of a written document's
  secrets (and, for a route of the host's own files, of the entry's), as
  it did the trace, the headers and errors: text, and a map or list at
  any depth, over the port and over HTTP, for secrets of at least 8
  bytes. A binary that is not valid UTF-8 is scrubbed only under a
  content type that says text, and otherwise left as it is.

## 0.9.5 (2026-12-20)

A host's process starts from an allowlist of the node's environment, not
from all of it less the proxy's own secrets.

- `Host.child_env/3`: a member keeps `PATH`, `HOME`, `USER`, `LOGNAME`,
  `SHELL`, `TMPDIR`, `LANG`, `LC_ALL`, `LC_CTYPE`, `TZ` and `JAVA_HOME`
  (`Host.inherited_env/0`), and every other variable of the node is unset.
  Outside dev a `secret_env` value is an `${env:NAME}` reference, so before
  this each tenant's host held every other host's credentials, and any
  cloud credential the deployment set.
- `inherit_env`, a field every host takes: the names of further variables
  its members keep (a driver's own settings, `JAVA_TOOL_OPTIONS`).
  `problem/1` refuses one that is not a variable's name;
  `inherit_env/1` reads it.
- **Upgrading:** a host that relied on a variable of the node beyond the
  allowlist, and not in its `env` or `secret_env`, lists it in
  `inherit_env`.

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
