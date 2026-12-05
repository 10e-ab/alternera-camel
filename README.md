# Alternera Camel and Command

[![CI](https://github.com/10e-ab/alternera-camel/actions/workflows/ci.yml/badge.svg)](https://github.com/10e-ab/alternera-camel/actions/workflows/ci.yml)

[Alternera](https://github.com/10e-ab/alternera) is an HTTP proxy and API
gateway. It records the traffic that passes through it, and runs each
exchange through a *pipeline* of steps that check, change, mock or answer
requests and responses. This repository holds three packages that let a
pipeline step call code outside the proxy, run as OS processes the proxy
supervises, under the Apache License 2.0:

- [`alternera_plugin_hosts`](alternera_plugin_hosts): the plugin hosts'
  runtime. It starts and supervises the host processes in pools, speaks
  the protocol to them (frames on file descriptors 3 and 4, or HTTP), and
  provides the step and the step editor both plugins below run. It holds no
  plugin of its own.
- [`alternera_plugin_camel`](alternera_plugin_camel): the **Camel** step,
  which calls an [Apache Camel](https://camel.apache.org) route on a Camel
  host, and a message source that takes messages from Camel (RabbitMQ
  today) for a pipeline trigger. The Camel host is a Java program:
  [`host_runtime`](alternera_plugin_camel/host_runtime) is its library and
  [`plugin_host`](alternera_plugin_camel/plugin_host) a host project to
  start from.
- [`alternera_plugin_command`](alternera_plugin_command): the **Command**
  step, which calls an operation of any program that speaks the protocol,
  in whatever language it is written.

The packages depend on the
[Alternera SDK](https://github.com/10e-ab/alternera-sdk) and on nothing of
the proxy. Alternera builds them in; whoever runs the proxy configures the
hosts and the tenant each belongs to (each package's README shows how).

## A Camel host

Every Camel route that starts at `direct:<name>` is an operation a step can
call. From `plugin_host/examples/routes/greet.yaml`:

```yaml
- route:
    id: greet
    description: Greets input.name.
    from:
      uri: direct:greet
      steps:
        - setBody:
            simple: "Hello ${body[name]}"
```

A host is an ordinary Maven project that depends on the runtime and lists
the Camel components it uses. Building one needs JDK 21 and Maven 3.9:

```bash
alternera_plugin_camel/build_hosts.sh
```

That installs the runtime in the local Maven repository and builds
`plugin_host`, whose `target/lib/` is the classpath a host entry runs on
by default. `plugin_host/README.md` covers hosts of your own, the optional
GraalVM native image, and the examples; `host_runtime/README.md` the
protocol and the rules for routes a step writes itself.

## Documentation

- [`docs/internals.adoc`](docs/internals.adoc): how the runtime and both
  plugins work, one chapter per package.
- [`alternera_plugin_camel/docs/camel.md`](alternera_plugin_camel/docs/camel.md):
  the Camel step's page in Alternera's user guide.
- [`CONTRIBUTING.md`](CONTRIBUTING.md): tests, changing these packages
  together with Alternera, and releases.

## Licence

Copyright 2026 10:e AB. Licensed under the Apache License, Version 2.0
([`LICENSE`](LICENSE)); each package carries its own `LICENSE` and
`NOTICE`. Alternera itself is under the Elastic License 2.0.
