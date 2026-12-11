defmodule Alternera.Plugins.Camel.InstallationSchemaTest do
  @moduledoc """
  The Camel hosts as the installation's settings file gives them, checked
  against `Plugins.Camel.installation_schema/0`: what the package reads
  (`PluginHosts.configured/1`, `host_spec/1`) comes out of the check.
  """
  use ExUnit.Case, async: true

  alias Alternera.Plugin.Installation
  alias Alternera.Plugins.Camel

  test "a YAML host entry becomes the entry the hosts runtime reads" do
    section = %{
      "hosts" => [
        %{
          "name" => "erp-routes",
          "tenant" => "acme",
          "pool" => %{"min" => 1, "max" => 4},
          "root" => "/opt/camel/erp",
          "routes" => ["file:/opt/camel/erp/routes/*.yaml"],
          "protocol" => "http2",
          "reload" => "watch",
          "env" => %{"ERP_HOME" => "/opt/erp"},
          "secret_env" => %{"ERP_PASSWORD" => "hunter2"},
          "host_opts" => %{"max_in_flight" => 8},
          "written_routes" => %{"components" => ["sql"], "max_pool_size" => 2}
        }
      ]
    }

    assert {:ok, [hosts: [entry]]} = Installation.check(Camel.installation_schema(), section)

    assert %{
             name: "erp-routes",
             tenant: "acme",
             pool: %{min: 1, max: 4},
             protocol: :http2,
             reload: :watch,
             env: %{"ERP_HOME" => "/opt/erp"},
             host_opts: %{max_in_flight: 8},
             written_routes: %{components: ["sql"], max_pool_size: 2}
           } = entry

    assert Alternera.PluginHosts.problem(entry) == nil

    assert Alternera.PluginHosts.host_env(entry) == [
             {"ERP_HOME", "/opt/erp"},
             {"ERP_PASSWORD", "hunter2"}
           ]

    assert Alternera.PluginHosts.host_opts(entry) == [max_in_flight: 8]

    assert %{env: [{"ERP_HOME", "/opt/erp"}, {"ERP_PASSWORD", "hunter2"}]} =
             Camel.host_spec(entry)

    # The admin page and logs see the secret variable's name, not its value.
    assert Installation.mask(Camel.installation_schema(), section)["hosts"]
           |> hd()
           |> Map.fetch!("secret_env") == %{"ERP_PASSWORD" => "********"}
  end

  test "mistakes come back with their paths" do
    section = %{
      "hosts" => [
        %{"name" => "Bad Name", "pool" => %{"max" => 100}, "protocol" => "pigeon", "size" => 2}
      ]
    }

    assert {:error, errors} = Installation.check(Camel.installation_schema(), section)

    texts =
      errors |> Enum.map(&Installation.error_text("alternera_plugin_camel", &1)) |> Enum.sort()

    assert "alternera_plugin_camel.hosts[0].size is not a setting" in texts
    assert "alternera_plugin_camel.hosts[0].tenant is required" in texts
    assert "alternera_plugin_camel.hosts[0].pool.max must be a whole number from 1 to 64" in texts
    assert Enum.any?(texts, &(&1 =~ "hosts[0].name must match"))
    assert Enum.any?(texts, &(&1 =~ "hosts[0].protocol must be frames"))
  end

  test "the schema is well formed" do
    assert Alternera.Plugin.Test.installation_problems(Camel) == []
  end
end
