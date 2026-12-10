defmodule Alternera.Plugins.CamelSettingsTest do
  @moduledoc """
  A Camel step's settings are cast from its schema (`settings: :cast`):
  each error keyed at its field, in the SDK's words, and
  `PluginHosts.Step.settings_opts/2` keeping only what the schema cannot
  say. Its source's settings are cast from `source_schema/0`.
  """
  use ExUnit.Case, async: true

  alias Alternera.Plugin.Settings
  alias Alternera.Plugins.Camel

  @base %{"direction" => "request", "host" => "erp", "route" => "customer.lookup"}

  defp errors(settings),
    do: Camel |> Settings.errors(Map.merge(@base, settings)) |> Enum.map(&{&1.key, &1.rule})

  test "the schema's checks: each error at its field" do
    assert errors(%{"host" => "ERP", "route" => "a b", "bogus" => 1}) == [
             {["bogus"], :unknown},
             {["host"], :pattern},
             {["route"], :pattern}
           ]

    assert {:error, ["host is required"]} = Camel.init(Map.delete(@base, "host"))

    assert errors(%{"definition" => String.duplicate("x", 64 * 1024 + 1)}) ==
             [{["definition"], :length}]
  end

  test "a blank definition is refused in words, not by a pattern" do
    assert errors(%{"definition" => "  \n"}) == [{["definition"], :plugin}]
    assert errors(%{"definition" => ""}) == [{["definition"], :plugin}]

    assert {:error, ["definition is empty: write the routes, or call one on the host"]} =
             Camel.init(Map.put(@base, "definition", " "))

    # A stored blank document still refuses a load: it is not dropped to
    # call a host route of the same name instead.
    assert {:error, ["definition is empty" <> _]} =
             Camel.load(Map.put(@base, "definition", ""))

    assert {:ok, %{definition: "- route: {}"}} =
             Camel.init(Map.merge(@base, %{"route" => "x", "definition" => "- route: {}"}))
  end

  test "a content type is a source's; an empty one is none" do
    assert errors(%{"content_type" => "text/csv"}) == [{["content_type"], :requires}]

    assert errors(%{"content_type" => "csv", "source" => %{"in" => "request_body"}}) ==
             [{["content_type"], :pattern}]

    assert {:ok, %{content_type: nil}} = Camel.init(Map.put(@base, "content_type", ""))
  end

  test "an input row takes a value or a from location" do
    assert errors(%{"inputs" => [%{"name" => "a"}]}) == [{["inputs", 0], :plugin}]

    assert {:error, ["input 1: a needs a value or a from location"]} =
             Camel.init(Map.put(@base, "inputs", [%{"name" => "a"}]))

    assert errors(%{
             "inputs" => [
               %{"name" => "a", "value" => "v", "from" => %{"in" => "vars", "name" => "x"}}
             ]
           }) == [{["inputs", 0, "from"], :at_most_one}]

    # An empty value still holds the key: the parser refuses it beside a from.
    assert errors(%{
             "inputs" => [
               %{"name" => "a", "value" => "", "from" => %{"in" => "vars", "name" => "x"}}
             ]
           }) == [{["inputs", 0], :plugin}]

    assert errors(%{"inputs" => [%{"name" => "1a", "value" => "v"}]}) ==
             [{["inputs", 0, "name"], :pattern}]
  end

  test "an input's value may be empty text, as the editor's Add stores it" do
    # The rows Add and Add the n missing append: an empty value and, with
    # destinations, the listed input's `as`.
    inputs = [
      %{"name" => "id", "value" => ""},
      %{"name" => "who", "value" => "", "as" => "header"},
      %{"name" => "tag", "value" => "", "omit_empty" => true}
    ]

    assert errors(%{"inputs" => inputs}) == []

    assert {:ok,
            %{
              inputs: [
                %{name: "id", value: "", as: :field, at: ["inputs", 0, "value"]},
                %{name: "who", value: "", as: :header},
                %{name: "tag", value: "", omit_empty: true}
              ]
            }} = Camel.init(Map.put(@base, "inputs", inputs))

    assert {:ok, %{inputs: [_, _, _]}, []} = Camel.load(Map.put(@base, "inputs", inputs))

    # A stored row with neither key is still skipped by a lenient load.
    assert {:ok, %{inputs: [%{name: "id", at: ["inputs", 1, "value"]}]},
            ["skipped: input 1: a needs a value or a from location"]} =
             Camel.load(
               Map.put(@base, "inputs", [%{"name" => "a"}, %{"name" => "id", "value" => ""}])
             )
  end

  test "stored settings keep their shape: a boolean or number value is its text" do
    assert {:ok, %{inputs: [%{name: "n", value: "3"}, %{name: "b", value: "true"}]}} =
             Camel.init(
               Map.put(@base, "inputs", [
                 %{"name" => "n", "value" => 3},
                 %{"name" => "b", "value" => true}
               ])
             )

    assert {:ok, %{direction: :request}} = Camel.init(Map.put(@base, "direction", "answer"))
  end

  test "a written document's entry is a route's direct name" do
    settings = %{"route" => "a:b", "definition" => "- route: {}"}
    assert errors(settings) == [{["route"], :plugin}]

    assert {:error, ["route must name a route of the routes written here" <> _]} =
             Camel.init(Map.merge(@base, settings))
  end

  test "an input name is passed once, and none Camel reserves" do
    assert errors(%{"inputs" => [%{"name" => "CamelSqlQuery", "value" => "v"}]}) ==
             [{["inputs", 0, "name"], :plugin}]

    assert {:error, ["input 2: a is passed twice"]} =
             Camel.init(
               Map.put(@base, "inputs", [
                 %{"name" => "a", "value" => "1"},
                 %{"name" => "a", "value" => "2"}
               ])
             )

    assert errors(%{
             "inputs" => [%{"name" => "a", "value" => "1"}, %{"name" => "a", "value" => "2"}]
           }) == [{["inputs", 1], :plugin}]
  end

  test "a field row needs a call without a source, which is then the body" do
    source = %{"in" => "request_body"}

    assert errors(%{
             "source" => source,
             "inputs" => [%{"name" => "a", "value" => "v", "as" => "field"}]
           }) == [{["inputs", 0, "as"], :plugin}]

    assert {:ok, %{inputs: [%{name: "a", as: :header}]}} =
             Camel.init(
               Map.merge(@base, %{
                 "source" => source,
                 "inputs" => [%{"name" => "a", "value" => "v"}]
               })
             )
  end

  test "a lenient load keeps each row's stored index: its template and its errors" do
    # The schema refuses the first row and the step the third and fourth:
    # each is skipped by where it is stored, and the second keeps its place.
    inputs = [
      %{"name" => "1bad", "value" => "v"},
      %{"name" => "id", "value" => "${path.id}"},
      %{"name" => "id", "value" => "again"},
      %{"name" => "CamelSqlQuery", "value" => "v"}
    ]

    assert {:ok, %{inputs: [%{name: "id", at: ["inputs", 1, "value"]}]}, skipped} =
             Camel.load(Map.put(@base, "inputs", inputs))

    assert ["skipped: input 1: name must match" <> _ | rest] = skipped

    assert Enum.sort(rest) == [
             "skipped: input 3: id is passed twice",
             "skipped: input 4: name CamelSqlQuery is a name the Camel host reserves"
           ]
  end

  test "a step error outside any row still refuses a load" do
    assert {:error, ["route must name a route of the routes written here" <> _]} =
             Camel.load(Map.merge(@base, %{"route" => "a:b", "definition" => "- route: {}"}))
  end

  describe "the source" do
    alias Alternera.Plugins.Camel.Source

    test "trims its names and pushes by default" do
      assert {:ok, %{host: "erp", source: "orders", delivery: :push}} =
               Source.source_init(%{"host" => " erp ", "source" => "orders"})

      assert {:ok, %{delivery: :pull}} =
               Source.source_init(%{"host" => "erp", "source" => "orders", "delivery" => "pull"})
    end

    test "refuses in the SDK's words, every field at once" do
      assert {:error, ["host is required", "source is required"]} = Source.source_init(%{})

      assert {:error,
              [
                "host must match " <> _,
                "source must match " <> _,
                "delivery must be push or pull"
              ]} =
               Source.source_init(%{"host" => "ERP", "source" => "o rders", "delivery" => "x"})
    end
  end
end
