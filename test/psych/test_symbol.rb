# frozen_string_literal: true
require_relative 'helper'

module Psych
  class TestSymbol < TestCase
    def test_cycle_empty
      assert_cycle :''
    end

    def test_cycle_colon
      # Known limitation: libyaml's emitter adds a non-specific "!" tag when it
      # must quote a scalar that was requested plain, preserving the plain
      # resolution (so ":" round-trips as a Symbol). libfyaml's streaming
      # emitter does not synthesize that tag, so a Symbol whose name is a YAML
      # indicator character reloads as a String.
      omit 'libfyaml does not round-trip symbols named after YAML indicators' if libfyaml?
      assert_cycle :':'
    end

    def test_cycle
      assert_cycle :a
    end

    def test_stringy
      assert_cycle :"1"
    end

    def test_cycle_newline
      assert_cycle :"\n"
      assert_cycle :"foo\nbar"
      assert_cycle :"foo\n"
      assert_equal({ "foo\nbar": 1 }, Psych.unsafe_load(Psych.dump({ "foo\nbar": 1 })))
    end

    def test_cycle_surrounding_quotes
      assert_cycle :"'foo'"
      assert_cycle :'"foo"'
      assert_cycle :"'foo' bar"
      assert_cycle :"''"
      assert_cycle :"foo's"
      assert_cycle :"'"
    end

    def test_load_quoted
      assert_equal :"1", Psych.load("--- :'1'\n")
    end
  end
end
