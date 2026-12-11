defmodule AlterneraPluginHosts.MixProject do
  use Mix.Project

  @version "0.9.3"
  @source_url "https://github.com/10e-ab/alternera-camel"

  def project do
    [
      app: :alternera_plugin_hosts,
      version: @version,
      description:
        "The plugin hosts' runtime for Alternera: programs in another language run as supervised OS processes, and the pipeline step that calls them. Used by alternera_plugin_camel and alternera_plugin_command.",
      package: package(),
      docs: docs(),
      source_url: @source_url,
      elixir: "~> 1.19",
      start_permanent: Mix.env() == :prod,
      deps: deps()
    ]
  end

  # No application module: each kind's plugin package starts its own
  # `PluginHosts.Supervisor`.
  def application do
    [extra_applications: [:logger, :crypto, :public_key, :ssl]]
  end

  defp deps do
    [
      sdk(:alternera_plugin_sdk, "~> 0.10.2"),
      # The step editor core (`PluginHosts.StepEditor`).
      sdk(:alternera_plugin_editor, "~> 0.10.0"),
      # MessagePack payloads of a host over Ports (`PluginHosts.Frame`).
      {:msgpax, "~> 2.4"},
      # The per-start certificate of a host over HTTPS (`PluginHosts.Host`).
      {:x509, "~> 0.9"},
      {:jason, "~> 1.2"},
      {:ex_doc, "~> 0.34", only: :dev, runtime: false}
    ]
  end

  defp package do
    [
      licenses: ["Apache-2.0"],
      links: %{"GitHub" => @source_url, "Alternera" => "https://github.com/10e-ab/alternera"},
      files: ~w(lib docs mix.exs README.md CHANGELOG.md LICENSE NOTICE)
    ]
  end

  defp docs do
    [
      main: "readme",
      extras: ["README.md", "CHANGELOG.md"],
      source_ref: "v#{@version}",
      source_url_pattern:
        "#{@source_url}/blob/v#{@version}/alternera_plugin_hosts/%{path}#L%{line}"
    ]
  end

  # The SDK's packages from Hex (their source is github.com/10e-ab/alternera-sdk),
  # or from a checkout of that repository when ALTERNERA_SDK_PATH names one,
  # while a contract and this code change together. Overridden only from a
  # checkout, where the SDK's packages name each other by path: Hex refuses
  # to build a package with an overridden dependency.
  defp sdk(app, requirement) do
    case System.get_env("ALTERNERA_SDK_PATH") do
      unset when unset in [nil, ""] ->
        {app, requirement}

      checkout ->
        # Absolute only: Mix evaluates a package's mix.exs from that package's
        # directory, where a relative path names somewhere else.
        if Path.type(checkout) != :absolute,
          do: Mix.raise("ALTERNERA_SDK_PATH must be an absolute path, got: #{checkout}")

        {app, path: Path.join(checkout, Atom.to_string(app)), override: true}
    end
  end
end
