# frozen_string_literal: true
require_relative 'helper'
require 'tempfile'

module Psych
  class TestMaxDepth < TestCase
    def nested_sequence depth
      "[" * depth + "]" * depth
    end

    def nested_mapping depth
      "{a: " * depth + "b" + "}" * depth
    end

    def test_collections_up_to_the_limit
      assert_equal [[[]]], Psych.safe_load(nested_sequence(3), max_depth: 3)
      assert_equal({ "a" => { "a" => "b" } }, Psych.safe_load(nested_mapping(2), max_depth: 2))
      assert_equal "a", Psych.safe_load("a", max_depth: 0)
    end

    def test_collections_beyond_the_limit
      [nested_sequence(4), nested_mapping(4), "[{a: [{b: c}]}]", "- - - - a\n", "a:\n b:\n  c:\n   d: e\n"].each do |yaml|
        e = assert_raise(Psych::DepthError, yaml) { Psych.safe_load(yaml, max_depth: 3) }
        assert_match(/limit of 3/, e.message)
      end
      assert_raise(Psych::DepthError) { Psych.safe_load("[]", max_depth: 0) }
    end

    def test_siblings_do_not_add_depth
      yaml = "- [a]\n- {b: c}\n" * 10
      assert_equal 20, Psych.safe_load(yaml, max_depth: 2).size
    end

    def test_complex_keys_are_counted
      assert_raise(Psych::DepthError) { Psych.safe_load("? [[a]]\n: b\n", max_depth: 2) }
    end

    # Only build the tree, because converting it to Ruby is recursive and can
    # exhaust the stack on JRuby.
    def test_no_limit_by_default
      node = Psych.parse(nested_sequence(200))
      depth = 0
      depth += 1 while node = node.children.first
      assert_equal 200, depth
    end

    def test_parsing_stops_at_the_limit
      yaml = "[[[\n" + "a,\n" * 10_000 + "}"
      assert_raise(Psych::SyntaxError) { Psych.safe_load(yaml) }
      assert_raise(Psych::DepthError) { Psych.safe_load(yaml, max_depth: 2) }
    end

    def test_parser_can_be_reused_after_an_error
      parser = Psych::Parser.new(TreeBuilder.new(max_depth: 2))
      assert_raise(Psych::SyntaxError) { parser.parse("[a") }
      parser.parse("[[a]]")
      assert_equal [[["a"]]], parser.handler.root.to_ruby

      assert_raise(Psych::DepthError) { parser.parse("[[[a]]]") }
      parser.parse("[[a]]")
      assert_equal [[["a"]]], parser.handler.root.to_ruby
    end

    def test_loading_methods
      %i[load safe_load unsafe_load parse parse_stream load_stream safe_load_stream].each do |name|
        assert_nothing_raised(name.to_s) { Psych.public_send(name, "[[a]]", max_depth: 2) }
        assert_raise(Psych::DepthError, name.to_s) { Psych.public_send(name, "[[a]]", max_depth: 1) }
      end
    end

    def test_stream_methods_with_a_block
      yaml = "--- [a]\n--- [b]\n--- [[c]]\n"
      %i[parse_stream load_stream].each do |name|
        count = 0
        assert_raise(Psych::DepthError, name.to_s) do
          Psych.public_send(name, yaml, max_depth: 1) { count += 1 }
        end
        assert_equal 2, count
      end
    end

    def test_file_methods
      Tempfile.create(["max_depth", ".yml"]) do |t|
        t.write "[[a]]"
        t.close
        %i[load_file safe_load_file unsafe_load_file parse_file].each do |name|
          assert_nothing_raised(name.to_s) { Psych.public_send(name, t.path, max_depth: 2) }
          assert_raise(Psych::DepthError, name.to_s) { Psych.public_send(name, t.path, max_depth: 1) }
        end
      end
    end
  end
end
