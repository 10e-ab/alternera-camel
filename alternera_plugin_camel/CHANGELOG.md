# Changelog

## 0.9.5 (2026-12-20)

A Camel host's JVM starts from an allowlist of the proxy's environment
(`alternera_plugin_hosts` 0.9.5): an entry lists any further variable it
needs in `inherit_env`, which `host_spec/1` passes on.

## 0.9.4 (2026-12-18)

Security fixes in the Camel host's guard for written routes
(`host_runtime`). A host that takes written routes must be rebuilt
(`build_hosts.sh`).

- Simple could be evaluated where the guard did not read it. Refused now:
  `${` in an expression that is neither simple nor a constant (a
  `jsonpath` path, which camel-jsonpath evaluates as simple first; the
  guard also turns `allowSimple` off on the definition), a name of
  `setHeader`, `setProperty` or `setVariable` that is not a plain name,
  a log's `logLanguage`, a split's `resumeStrategy`, `watermarkKey` and
  `watermarkExpression`, and a variable's `global:` or `route:` store.
- A `{{NAME}}` value was checked nowhere, and Camel fills it in before it
  parses the expression or URI. Refused now: a value a route reads that
  holds `${`, `$simple{` or `{{`, or that makes one with the text or
  value beside it once filled in (`$` before `{env:X}`), and a URI that
  with its values filled in names another bean or has other options than
  the text.
- `tokenize` evaluates its `token`, `endToken` and `groupDelimiter` as
  simple. On a host whose `languages` list a language besides the
  guard's own, `${` is refused in every text option of its expressions.
- A written route could hand a host route in `calls` one of Camel's
  control headers (`CamelSqlQuery`, `CamelHttpUri`, `CamelFileName`).
  `setHeader` and `setProperty` of a `Camel…` or `org.apache.camel.…`
  name are refused, and so is a `setHeader` of an `Alternera…` name. The
  call of a host route takes those headers, and the `Camel…` exchange
  properties, off the message first.
- An endpoint's autowired option counts as set only when Camel reads it
  as an option, not when its name appears inside another option's
  `RAW(…)`.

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
