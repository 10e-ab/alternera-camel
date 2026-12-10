# Changelog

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
