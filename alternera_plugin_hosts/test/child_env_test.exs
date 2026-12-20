defmodule Alternera.PluginHosts.ChildEnvTest do
  @moduledoc """
  A member starts from an allowlist of the node's environment
  (`Host.child_env/3`): a secret the node holds for another host, another
  tenant or the proxy reaches no member that does not name it in its
  entry's `inherit_env`.
  """
  use ExUnit.Case, async: true

  alias Alternera.PluginHosts
  alias Alternera.PluginHosts.Host

  @node %{
    "PATH" => "/usr/bin:/bin",
    "HOME" => "/home/alternera",
    "LANG" => "C.UTF-8",
    "TENANT_A_DB_PASSWORD" => "a-secret",
    "AWS_SECRET_ACCESS_KEY" => "cloud",
    "SESSION_COOKIE_KEY" => "session",
    "SECRET_KEY_BASE" => "proxy",
    "DRIVER_SETTING" => "kept on request"
  }

  defp unset(env), do: for({name, false} <- env, do: to_string(name))

  defp set(env),
    do: for({name, value} <- env, value != false, do: {to_string(name), to_string(value)})

  test "every variable outside the allowlist is unset" do
    env = Host.child_env(%{}, [], @node)

    assert Enum.sort(unset(env)) ==
             ~w(AWS_SECRET_ACCESS_KEY DRIVER_SETTING SECRET_KEY_BASE SESSION_COOKIE_KEY TENANT_A_DB_PASSWORD)

    assert set(env) == []
  end

  test "an entry's inherit_env keeps the variables it names" do
    env = Host.child_env(%{inherit_env: ["DRIVER_SETTING"]}, [], @node)
    refute "DRIVER_SETTING" in unset(env)
    assert "TENANT_A_DB_PASSWORD" in unset(env)
  end

  test "what the spec sets comes after the unsets and wins" do
    env = Host.child_env(%{}, [{"TENANT_A_DB_PASSWORD", "own"}, {"PATH", "/opt/bin"}], @node)
    assert List.last(env) == {~c"PATH", ~c"/opt/bin"}
    assert {"TENANT_A_DB_PASSWORD", "own"} in set(env)
  end

  test "a real child sees only the allowlist and what was set" do
    System.put_env("ALTERNERA_CHILD_ENV_TEST_SECRET", "leaked")
    on_exit(fn -> System.delete_env("ALTERNERA_CHILD_ENV_TEST_SECRET") end)

    env = Host.child_env(%{}, [{"OWN", "1"}])
    port = Port.open({:spawn_executable, "/usr/bin/env"}, [:binary, :exit_status, env: env])
    output = collect(port, "")

    refute output =~ "ALTERNERA_CHILD_ENV_TEST_SECRET"
    assert output =~ "OWN=1"
    names = output |> String.split("\n", trim: true) |> Enum.map(&hd(String.split(&1, "=")))
    assert names -- ["OWN" | Host.inherited_env()] == []
  end

  defp collect(port, acc) do
    receive do
      {^port, {:data, data}} -> collect(port, acc <> data)
      {^port, {:exit_status, 0}} -> acc
    after
      5_000 -> flunk("env did not finish")
    end
  end

  test "an entry's inherit_env must be a list of variable names" do
    entry = %{name: "erp", tenant: "acme"}
    assert PluginHosts.problem(Map.put(entry, :inherit_env, ["JAVA_OPTS", "X_1"])) == nil
    assert PluginHosts.problem(Map.put(entry, :inherit_env, ["1X"])) =~ "`inherit_env`"
    assert PluginHosts.problem(Map.put(entry, :inherit_env, "JAVA_OPTS")) =~ "`inherit_env`"
    assert PluginHosts.inherit_env(Map.put(entry, :inherit_env, ["JAVA_OPTS"])) == ["JAVA_OPTS"]
    assert PluginHosts.inherit_env(entry) == []
  end
end
