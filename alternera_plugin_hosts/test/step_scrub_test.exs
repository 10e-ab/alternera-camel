defmodule Alternera.PluginHosts.StepScrubTest do
  @moduledoc """
  What a step takes out of a host's answer (`PluginHosts.Step.scrubbed/2`):
  the secrets of a written document, or of the host's entry, from the
  trace, the headers, an error and the answer's body.
  """
  use ExUnit.Case, async: true

  alias Alternera.PluginHosts.Step

  @secrets %{"secret.KEY" => "hunter2 & co", "REGION" => "eu-north"}

  test "a port answer's body is scrubbed, text at any depth" do
    answer =
      {:ok,
       %{
         "body" => %{
           "auth" => "hunter2 & co",
           "hunter2 & co" => ["Bearer hunter2 & co", 7, nil, true],
           "region" => "eu-north"
         },
         "headers" => %{"x-key" => "hunter2 & co"},
         "trace" => [%{"label" => "http:partner?key=hunter2%20%26%20co"}]
       }}

    assert Step.scrubbed(answer, @secrets) ==
             {:ok,
              %{
                "body" => %{
                  "auth" => "{{secret.KEY}}",
                  "{{secret.KEY}}" => ["Bearer {{secret.KEY}}", 7, nil, true],
                  "region" => "eu-north"
                },
                "headers" => %{"x-key" => "{{secret.KEY}}"},
                "trace" => [%{"label" => "http:partner?key={{secret.KEY}}"}]
              }}
  end

  test "a text body is scrubbed in its encoded forms too" do
    for form <- ["hunter2 & co", "hunter2+%26+co", "hunter2%20%26%20co"] do
      assert Step.scrubbed({:ok, %{"body" => "key=#{form};"}}, @secrets) ==
               {:ok, %{"body" => "key={{secret.KEY}};"}}
    end
  end

  test "an HTTP answer's body is scrubbed, decoded JSON and text alike" do
    assert Step.scrubbed({:ok, "sent hunter2 & co", "text/plain"}, @secrets) ==
             {:ok, "sent {{secret.KEY}}", "text/plain"}

    assert Step.scrubbed({:ok, %{"sent" => ["hunter2 & co"]}, "application/json"}, @secrets) ==
             {:ok, %{"sent" => ["{{secret.KEY}}"]}, "application/json"}
  end

  test "a body that is not UTF-8 text passes unharmed, whatever bytes it holds" do
    binary = <<0xFF, 0xD8, "hunter2 & co", 0xC3, 0x28>>
    refute String.valid?(binary)

    assert Step.scrubbed({:ok, binary, "image/jpeg"}, @secrets) == {:ok, binary, "image/jpeg"}
    assert Step.scrubbed({:ok, %{"body" => binary}}, @secrets) == {:ok, %{"body" => binary}}

    assert Step.scrubbed(
             {:ok, %{"body" => %{"file" => binary, "note" => "hunter2 & co"}}},
             @secrets
           ) ==
             {:ok, %{"body" => %{"file" => binary, "note" => "{{secret.KEY}}"}}}
  end

  test "non-UTF-8 text is scrubbed byte for byte when its type says text" do
    latin1 = <<"cl", 0xE9, ": hunter2 & co">>
    refute String.valid?(latin1)

    assert Step.scrubbed({:ok, latin1, "text/plain; charset=ISO-8859-1"}, @secrets) ==
             {:ok, <<"cl", 0xE9, ": {{secret.KEY}}">>, "text/plain; charset=ISO-8859-1"}

    assert Step.scrubbed({:ok, latin1, "application/problem+json"}, @secrets) ==
             {:ok, <<"cl", 0xE9, ": {{secret.KEY}}">>, "application/problem+json"}

    assert Step.scrubbed({:ok, latin1, "application/octet-stream"}, @secrets) ==
             {:ok, latin1, "application/octet-stream"}

    assert Step.scrubbed({:ok, latin1, nil}, @secrets) == {:ok, latin1, nil}
  end

  test "a short secret is left in a body, where it is ordinary text, and taken out elsewhere" do
    secrets = %{"secret.PIN" => "1234"}

    assert Step.scrubbed(
             {:ok, %{"body" => %{"order" => "A-12345"}, "headers" => %{"x-pin" => "1234"}}},
             secrets
           ) ==
             {:ok,
              %{"body" => %{"order" => "A-12345"}, "headers" => %{"x-pin" => "{{secret.PIN}}"}}}

    assert Step.scrubbed({:ok, "total 1234.50", "text/plain"}, secrets) ==
             {:ok, "total 1234.50", "text/plain"}
  end

  test "a secret escaped inside JSON text is scrubbed" do
    secrets = %{"secret.Q" => ~S(pa"ss\word!)}

    assert Step.scrubbed({:ok, ~S({"auth":"pa\"ss\\word!"}), "text/plain"}, secrets) ==
             {:ok, ~S({"auth":"{{secret.Q}}"}), "text/plain"}
  end

  test "a body without a secret, and an answer with no secrets to look for, are untouched" do
    answer = {:ok, %{"body" => "nothing here", "headers" => %{}}}
    assert Step.scrubbed(answer, @secrets) == answer

    assert Step.scrubbed({:ok, %{"body" => "hunter2 & co"}}, %{}) ==
             {:ok, %{"body" => "hunter2 & co"}}

    assert Step.scrubbed({:ok, nil, nil}, @secrets) == {:ok, nil, nil}
  end

  test "an error is scrubbed as before" do
    assert Step.scrubbed({:error, {:op_failed, "X", "refused hunter2 & co", %{}}}, @secrets) ==
             {:error, {:op_failed, "X", "refused {{secret.KEY}}", %{}}}
  end
end
