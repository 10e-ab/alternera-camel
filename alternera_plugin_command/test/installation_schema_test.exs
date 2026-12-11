defmodule Alternera.Plugins.Command.InstallationSchemaTest do
  @moduledoc """
  The Command hosts as the installation's settings file gives them,
  checked against `Plugins.Command.installation_schema/0`.
  """
  use ExUnit.Case, async: true

  alias Alternera.Plugin.Installation
  alias Alternera.Plugins.Command

  test "the schema is well formed" do
    assert Alternera.Plugin.Test.installation_problems(Command) == []
  end

  test "a YAML host entry becomes the program the hosts runtime starts" do
    section = %{
      "hosts" => [
        %{
          "name" => "report",
          "tenant" => "acme",
          "executable" => "/usr/local/bin/report",
          "args" => ["--json"],
          "cd" => "/srv/report",
          "env" => %{"MODE" => "fast", "WORKERS" => 4},
          "secret_env" => %{"API_TOKEN" => "t0k3n"}
        }
      ]
    }

    assert {:ok, [hosts: [entry]]} = Installation.check(Command.installation_schema(), section)
    assert Alternera.PluginHosts.problem(entry) == nil

    spec = Command.host_spec(entry)
    assert spec.env |> Enum.sort() == [{"API_TOKEN", "t0k3n"}, {"MODE", "fast"}, {"WORKERS", 4}]
  end

  test "an executable is required" do
    assert {:error, errors} =
             Installation.check(Command.installation_schema(), %{
               "hosts" => [%{"name" => "report", "tenant" => "acme"}]
             })

    assert Enum.any?(errors, &(&1.path == ["hosts", 0, "executable"]))
  end
end
