defmodule Alternera.Plugins.CommandContractTest do
  @moduledoc """
  The Command plugin keeps the SDK's contract, checked with the SDK's kit
  and no proxy around (`cd alternera_plugin_command && mix test`).
  The proxy's `plugin_contract_test` runs the same checks over its registry.
  """
  use ExUnit.Case, async: true
  use Alternera.Plugin.Test.Contract

  alias Alternera.Plugins.Command

  plugin_contract(Command,
    settings: [
      %{"direction" => "request", "host" => "erp", "operation" => "customer.lookup"},
      %{
        "direction" => "request",
        "host" => "erp",
        "operation" => "customer.lookup",
        "inputs" => [%{"name" => "id", "value" => "${path.id}"}],
        "source" => %{"in" => "request_body"},
        "targets" => [%{"output" => "body", "to" => %{"in" => "vars", "name" => "customer"}}]
      }
    ]
  )

  test "a command's inputs are one object: a row says nowhere else to go" do
    assert {:error, ["input 1: as is not a setting"]} =
             Command.init(%{
               "direction" => "request",
               "host" => "erp",
               "operation" => "x",
               "inputs" => [%{"name" => "a", "value" => "v", "as" => "header"}]
             })
  end

  test "an input's value may be empty text, as the editor's Add stores it" do
    assert {:ok, %{inputs: [%{name: "id", value: ""}]}} =
             Command.init(%{
               "direction" => "request",
               "host" => "erp",
               "operation" => "x",
               "inputs" => [%{"name" => "id", "value" => ""}]
             })

    assert {:error, ["input 1: id needs a value or a from location"]} =
             Command.init(%{
               "direction" => "request",
               "host" => "erp",
               "operation" => "x",
               "inputs" => [%{"name" => "id"}]
             })
  end

  test "a command's answer is its body alone: there is no headers output" do
    assert Enum.map(Command.outputs(), & &1.name) == ["body"]

    assert {:error, [~s{To row 1: no output "headers" (one of body)}]} =
             Command.init(%{
               "direction" => "request",
               "host" => "erp",
               "operation" => "x",
               "targets" => [%{"output" => "headers", "to" => %{"in" => "vars", "name" => "h"}}]
             })
  end

  test "a command reserves no input name, Camel's included" do
    assert {:ok, %{inputs: [%{name: "CamelSqlQuery"}]}} =
             Command.init(%{
               "direction" => "request",
               "host" => "erp",
               "operation" => "x",
               "inputs" => [%{"name" => "CamelSqlQuery", "value" => "v"}]
             })
  end
end
