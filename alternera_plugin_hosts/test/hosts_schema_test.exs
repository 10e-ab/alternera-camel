defmodule Alternera.PluginHosts.HostsSchemaTest do
  @moduledoc """
  `PluginHosts.hosts_schema/1` and the helpers that read an entry as the
  installation's file or Elixir config gives it (`host_env/1`,
  `host_opts/1`, `problem/1`).
  """
  use ExUnit.Case, async: true

  alias Alternera.Plugin.Installation
  alias Alternera.PluginHosts

  @schema PluginHosts.hosts_schema([
            %{key: "root", type: :string, required: false, description: "Its directory."}
          ])

  test "the schema is well formed and has no default that would wipe Elixir config's hosts" do
    assert Installation.schema_problems(@schema) == []
    assert {:ok, []} = Installation.check(@schema, %{})
  end

  test "host_env/1 reads both shapes; secret_env wins a name in both" do
    assert PluginHosts.host_env(%{env: [{"A", "1"}], secret_env: [{"A", "s"}, {"B", "t"}]}) ==
             [{"A", "s"}, {"B", "t"}]

    assert PluginHosts.host_env(%{env: %{"A" => "1"}}) == [{"A", "1"}]
    assert PluginHosts.host_env(%{env: [A: "1"]}) == [{"A", "1"}]
    assert PluginHosts.host_env(%{}) == []
  end

  test "host_opts/1 reads a keyword list or a map" do
    assert PluginHosts.host_opts(%{host_opts: [max_in_flight: 8]}) == [max_in_flight: 8]
    assert PluginHosts.host_opts(%{host_opts: %{max_in_flight: 8}}) == [max_in_flight: 8]
    assert PluginHosts.host_opts(%{}) == []
  end

  test "problem/1 refuses an env value a member cannot be given" do
    entry = %{name: "erp", tenant: "acme", env: %{"A" => %{"b" => 1}}}
    assert PluginHosts.problem(entry) =~ "`env` holds a value"
    assert PluginHosts.problem(%{entry | env: %{"A" => 1, "B" => true}}) == nil

    assert PluginHosts.problem(Map.put(entry, :env, %{}) |> Map.put(:secret_env, %{"S" => [1]})) =~
             "`secret_env`"
  end

  test "a secret_env value is masked, its name kept" do
    section = %{
      "hosts" => [%{"name" => "erp", "tenant" => "acme", "secret_env" => %{"P" => "x"}}]
    }

    assert Installation.mask(@schema, section) ==
             %{
               "hosts" => [
                 %{"name" => "erp", "tenant" => "acme", "secret_env" => %{"P" => "********"}}
               ]
             }
  end
end
