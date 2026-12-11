# Contributing

## Running the tests

Each package is a Mix project of its own, with its own tests. Inside this
repository the Camel and Command packages name `alternera_plugin_hosts` by
path, so the three change together.

```bash
cd alternera_plugin_hosts && mix deps.get && mix test
```

The Camel package's host tests start real JVMs and skip unless the host is
built: build it first (JDK 21 and Maven 3.9, pinned in the projects'
`.tool-versions`).

```bash
alternera_plugin_camel/build_hosts.sh
```

```bash
cd alternera_plugin_camel && mix deps.get && mix test
```

CI also checks formatting, compiles with warnings as errors, runs Sobelow,
renders `docs/internals.adoc` and builds each package for Hex.

## Changing these packages with Alternera

The tests that run these steps through real pipelines, with a proxy around
them (`test/alternera/plugins/camel_*_test.exs`,
`test/alternera/plugins/command_run_test.exs`,
`test/alternera/plugin_hosts/`), are in Alternera's repository. Alternera
names these packages by release, and takes them from a checkout of this
repository instead when `ALTERNERA_CAMEL_PATH` holds its absolute path.
From Alternera's checkout:

```bash
export ALTERNERA_CAMEL_PATH=/path/to/alternera-camel
```

```bash
mix deps.get && mix test test/alternera/plugins test/alternera/plugin_hosts
```

Those tests run the Camel host this checkout built, and skip without it.
Run them against a change here before tagging a release.

The internals chapters (`<package>/docs/internals.adoc`, gathered in
`docs/internals.adoc`) describe what the code does: a change to a mechanism
they describe updates them in the same commit. Render check:

```bash
asciidoctor -o /dev/null --failure-level=WARN docs/internals.adoc
```

## Releasing

1. Run Alternera's tests against `main` here (above).
2. Bump `@version` in the three `mix.exs` files, tag `v<version>`, and
   publish them to Hex (below).
3. In Alternera, change the three packages' requirement in
   `config/plugin_packages.exs` and update its `mix.lock` once they are on
   Hex.

## Publishing

A Hex package can depend only on Hex packages, so a published package names
its siblings by version: `ALTERNERA_CAMEL_PUBLISH=1` switches the path
dependency on `alternera_plugin_hosts` to `~> <version>`. The runtime goes
up first:

1. `alternera_plugin_hosts`
2. `alternera_plugin_camel`, `alternera_plugin_command`

Each command below runs from the repository root and fetches the package's
dependencies first: `mix hex.publish` stops with "the dependency is not
available" in a package whose dependencies were never fetched there.

```bash
cd alternera_plugin_hosts && ALTERNERA_CAMEL_PUBLISH=1 mix deps.get && ALTERNERA_CAMEL_PUBLISH=1 mix hex.publish
```

Once the runtime is on Hex, publish the two plugins. Each fetches the
runtime from Hex: with
`ALTERNERA_CAMEL_PUBLISH=1` it is a Hex dependency, which a checkout that
has only built it by path does not have yet, and `mix hex.publish` stops
with "the dependency is not available".

```bash
cd alternera_plugin_camel && ALTERNERA_CAMEL_PUBLISH=1 mix deps.get && ALTERNERA_CAMEL_PUBLISH=1 mix hex.publish
```

```bash
cd alternera_plugin_command && ALTERNERA_CAMEL_PUBLISH=1 mix deps.get && ALTERNERA_CAMEL_PUBLISH=1 mix hex.publish
```
