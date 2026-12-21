# frozen_string_literal: true
require_relative 'yaml_events'

module Psych
  module JSON
    ###
    # Psych::JSON::TreeBuilder is an event based AST builder.  Events are sent
    # to an instance of Psych::JSON::TreeBuilder and a JSON AST is constructed.
    class TreeBuilder < Psych::TreeBuilder
      include Psych::JSON::YAMLEvents

      def scalar value, anchor, tag, plain, quoted, style
        # Mapping children alternate between keys and values. JSON keys must
        # be strings even when the visitor emits a plain scalar for a field.
        if @last.mapping? && @last.children.length.even?
          super(value, anchor, nil, false, true, Nodes::Scalar::DOUBLE_QUOTED)
        else
          super
        end
      end
    end
  end
end
