defmodule Alternera.Plugins.CamelEditorTest do
  @moduledoc """
  The step editor shows a save error at its field: by its key in
  `setting_errors`, or, from a host that passes only the words, by the
  message that starts with the field's name.
  """
  use ExUnit.Case, async: true

  import Phoenix.LiveViewTest

  alias Alternera.Plugin.SettingError
  alias Alternera.Plugins.Camel.Editor

  @endpoint nil

  @settings %{
    "direction" => "request",
    "host" => "erp",
    "route" => "x",
    "source" => %{"in" => "nope"}
  }

  # The page's text, quotes unescaped.
  defp rendered(assigns) do
    Editor
    |> render_component(
      Map.merge(
        %{id: "e", prefix: "p", node_key: "n", settings: @settings, editor_src: "/editor.js"},
        assigns
      )
    )
    |> String.replace("&quot;", ~s("))
  end

  test "an error keyed at the source is shown there" do
    # The words in `errors` say nothing of the source: only its key does.
    assert rendered(%{
             errors: ["the step is wrong"],
             setting_errors: [SettingError.new(["source"], ~s(source: unknown location "nope"))]
           }) =~ ~s(Unknown location "nope")
  end

  test "without keyed errors, the words that name the source" do
    assert rendered(%{errors: [~s(source: unknown location "nope")]}) =~
             ~s(Source: unknown location "nope")
  end
end
