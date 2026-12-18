/***** BEGIN LICENSE BLOCK *****
 * Version: EPL 1.0/GPL 2.0/LGPL 2.1
 *
 * The contents of this file are subject to the Eclipse Public
 * License Version 1.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of
 * the License at http://www.eclipse.org/legal/epl-v10.html
 *
 * Software distributed under the License is distributed on an "AS
 * IS" basis, WITHOUT WARRANTY OF ANY KIND, either express or
 * implied. See the License for the specific language governing
 * rights and limitations under the License.
 *
 * Copyright (C) 2010 Charles O Nutter <headius@headius.com>
 *
 * Alternatively, the contents of this file may be used under the terms of
 * either of the GNU General Public License Version 2 or later (the "GPL"),
 * or the GNU Lesser General Public License Version 2.1 or later (the "LGPL"),
 * in which case the provisions of the GPL or the LGPL are applicable instead
 * of those above. If you wish to allow use of your version of this file only
 * under the terms of either the GPL or the LGPL, and not to allow others to
 * use your version of this file under the terms of the EPL, indicate your
 * decision by deleting the provisions above and replace them with the notice
 * and other provisions required by the GPL or the LGPL. If you do not delete
 * the provisions above, a recipient may use your version of this file under
 * the terms of any one of the EPL, the GPL or the LGPL.
 ***** END LICENSE BLOCK *****/
package org.jruby.ext.psych;

import org.jcodings.specific.UTF8Encoding;
import org.jruby.Ruby;
import org.jruby.RubyClass;
import org.jruby.RubyEncoding;
import org.jruby.RubyModule;
import org.jruby.RubyNumeric;
import org.jruby.RubyObject;
import org.jruby.RubyString;
import org.jruby.anno.JRubyMethod;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.Visibility;
import org.jruby.runtime.builtin.IRubyObject;
import org.jruby.util.ByteList;
import org.jruby.util.IOInputStream;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.LoadSettingsBuilder;
import org.snakeyaml.engine.v2.common.Anchor;
import org.snakeyaml.engine.v2.common.FlowStyle;
import org.snakeyaml.engine.v2.common.ScalarStyle;
import org.snakeyaml.engine.v2.events.AliasEvent;
import org.snakeyaml.engine.v2.events.DocumentEndEvent;
import org.snakeyaml.engine.v2.events.DocumentStartEvent;
import org.snakeyaml.engine.v2.events.Event;
import org.snakeyaml.engine.v2.events.MappingStartEvent;
import org.snakeyaml.engine.v2.events.ScalarEvent;
import org.snakeyaml.engine.v2.events.SequenceStartEvent;
import org.snakeyaml.engine.v2.exceptions.Mark;
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException;
import org.snakeyaml.engine.v2.exceptions.ParserException;
import org.snakeyaml.engine.v2.exceptions.ReaderException;
import org.snakeyaml.engine.v2.exceptions.ScannerException;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;
import org.snakeyaml.engine.v2.parser.Parser;
import org.snakeyaml.engine.v2.parser.ParserImpl;
import org.snakeyaml.engine.v2.scanner.ScannerImpl;
import org.snakeyaml.engine.v2.scanner.StreamReader;
import org.snakeyaml.engine.v2.schema.CoreSchema;

import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.jruby.ext.psych.PsychLibrary.YAMLEncoding.*;

/**
 * The parser is a cursor.  _next_event moves it to the next event, and the
 * readers answer for the event it is on.  lib/psych/parser.rb drives it and
 * calls the handler.
 */
public class PsychParser extends RubyObject {

    public static final String ENCODING_ANY = "ANY";
    public static final String ENCODING_UTF8 = "UTF8";
    public static final String ENCODING_UTF16LE = "UTF16LE";
    public static final String ENCODING_UTF16BE = "UTF16BE";
    public static final String CODE_POINT_LIMIT = "code_point_limit";

    private static final int INPUT_UNSUPPORTED = 0;
    private static final int INPUT_ACCEPTED = 1;

    private static final int EVENT_SYNTAX_ERROR = -1;
    private static final int EVENT_NONE = 0;
    private static final int EVENT_STREAM_START = 1;
    private static final int EVENT_STREAM_END = 2;
    private static final int EVENT_DOCUMENT_START = 3;
    private static final int EVENT_DOCUMENT_END = 4;
    private static final int EVENT_ALIAS = 5;
    private static final int EVENT_SCALAR = 6;
    private static final int EVENT_SEQUENCE_START = 7;
    private static final int EVENT_SEQUENCE_END = 8;
    private static final int EVENT_MAPPING_START = 9;
    private static final int EVENT_MAPPING_END = 10;

    public static void initPsychParser(Ruby runtime, RubyModule psych) {
        RubyClass psychParser = runtime.defineClassUnder("Parser", runtime.getObject(), PsychParser::new, psych);

        psychParser.defineConstant(ENCODING_ANY, runtime.newFixnum(YAML_ANY_ENCODING.ordinal()));
        psychParser.defineConstant(ENCODING_UTF8, runtime.newFixnum(YAML_UTF8_ENCODING.ordinal()));
        psychParser.defineConstant(ENCODING_UTF16LE, runtime.newFixnum(YAML_UTF16LE_ENCODING.ordinal()));
        psychParser.defineConstant(ENCODING_UTF16BE, runtime.newFixnum(YAML_UTF16BE_ENCODING.ordinal()));

        psychParser.defineConstant("INPUT_ACCEPTED", runtime.newFixnum(INPUT_ACCEPTED));
        psychParser.defineConstant("INPUT_UNSUPPORTED", runtime.newFixnum(INPUT_UNSUPPORTED));

        psychParser.defineConstant("EVENT_SYNTAX_ERROR", runtime.newFixnum(EVENT_SYNTAX_ERROR));
        psychParser.defineConstant("EVENT_STREAM_START", runtime.newFixnum(EVENT_STREAM_START));
        psychParser.defineConstant("EVENT_STREAM_END", runtime.newFixnum(EVENT_STREAM_END));
        psychParser.defineConstant("EVENT_DOCUMENT_START", runtime.newFixnum(EVENT_DOCUMENT_START));
        psychParser.defineConstant("EVENT_DOCUMENT_END", runtime.newFixnum(EVENT_DOCUMENT_END));
        psychParser.defineConstant("EVENT_ALIAS", runtime.newFixnum(EVENT_ALIAS));
        psychParser.defineConstant("EVENT_SCALAR", runtime.newFixnum(EVENT_SCALAR));
        psychParser.defineConstant("EVENT_SEQUENCE_START", runtime.newFixnum(EVENT_SEQUENCE_START));
        psychParser.defineConstant("EVENT_SEQUENCE_END", runtime.newFixnum(EVENT_SEQUENCE_END));
        psychParser.defineConstant("EVENT_MAPPING_START", runtime.newFixnum(EVENT_MAPPING_START));
        psychParser.defineConstant("EVENT_MAPPING_END", runtime.newFixnum(EVENT_MAPPING_END));

        psychParser.defineAnnotatedMethods(PsychParser.class);

        // defaults for SnakeYAML load settings
        LoadSettings defaults = LoadSettings.builder().build();
        psychParser.setInternalVariable(CODE_POINT_LIMIT, runtime.newFixnum(defaults.getCodePointLimit()));
    }

    public PsychParser(Ruby runtime, RubyClass klass) {
        super(runtime, klass);

        // prepare settings builder and apply global defaults
        LoadSettingsBuilder lsb = LoadSettings.builder();
        lsb.setSchema(new CoreSchema());
        lsb.setCodePointLimit(((IRubyObject) klass.getInternalVariable(CODE_POINT_LIMIT)).convertToInteger().getIntValue());
        this.loadSettingsBuilder = lsb;
    }

    private static Charset charsetFor(ThreadContext context, IRubyObject encoding) {
        int enc = RubyNumeric.num2int(encoding);

        if (enc == YAML_UTF16LE_ENCODING.ordinal()) return StandardCharsets.UTF_16LE;
        if (enc == YAML_UTF16BE_ENCODING.ordinal()) return StandardCharsets.UTF_16BE;
        if (enc == YAML_ANY_ENCODING.ordinal() || enc == YAML_UTF8_ENCODING.ordinal()) return StandardCharsets.UTF_8;

        throw context.runtime.newArgumentError("unknown encoding: " + enc);
    }

    private void setInput(Reader input) {
        this.input = input;
        this.parser = null;
        this.event = null;
        this.tagDirectives = null;
        this.peekFailure = null;
    }

    @JRubyMethod(name = "_set_string", visibility = Visibility.PRIVATE)
    public IRubyObject set_string(ThreadContext context, IRubyObject string, IRubyObject encoding) {
        Charset charset = charsetFor(context, encoding);

        // Copy, so a handler that modifies the string does not change the input.
        byte[] bytes = string.convertToString().getByteList().bytes();

        setInput(new InputStreamReader(new ByteArrayInputStream(bytes), charset));

        return context.runtime.newFixnum(INPUT_ACCEPTED);
    }

    @JRubyMethod(name = "_set_io", visibility = Visibility.PRIVATE)
    public IRubyObject set_io(ThreadContext context, IRubyObject io, IRubyObject encoding) {
        CharsetDecoder decoder = charsetFor(context, encoding).newDecoder();
        decoder.onMalformedInput(CodingErrorAction.REPORT);

        setInput(new InputStreamReader(new IOInputStream(io), decoder));

        return context.runtime.newFixnum(INPUT_ACCEPTED);
    }

    /**
     * Moves to the next event and returns its type, or EVENT_SYNTAX_ERROR when
     * there is a syntax error to read with the _error_* readers.
     */
    @JRubyMethod(name = "_next_event", visibility = Visibility.PRIVATE)
    public IRubyObject next_event(ThreadContext context) {
        Ruby runtime = context.runtime;

        try {
            if (peekFailure != null) {
                YamlEngineException failure = peekFailure;
                peekFailure = null;
                throw failure;
            }

            if (parser == null) {
                if (input == null) throw runtime.newRuntimeError("parser has no input");

                // Nothing is read from the input until the first event is asked for.
                LoadSettings loadSettings = loadSettingsBuilder.build();
                parser = new ParserImpl(loadSettings, new ScannerImpl(loadSettings, new StreamReader(loadSettings, input)));
                input = null;
            }

            if (!parser.hasNext()) return runtime.newFixnum(EVENT_NONE);

            event = parser.next();
            tagDirectives = null;

            return runtime.newFixnum(eventType(event));
        } catch (ParserException | ScannerException e) {
            return syntaxError(context, e);
        } catch (ReaderException e) {
            parser = null;
            errorLine = 0;
            errorColumn = 0;
            errorOffset = e.getPosition();
            errorProblem = e.getName();
            errorContext = e.toString();

            return runtime.newFixnum(EVENT_SYNTAX_ERROR);
        } catch (YamlEngineException e) {
            Throwable cause = e.getCause();

            // failure due to improperly encoded input
            if (cause instanceof MalformedInputException) {
                errorLine = -1;
                errorColumn = -1;
                errorOffset = ((MalformedInputException) cause).getInputLength();
                errorProblem = null;
                errorContext = null;

                return runtime.newFixnum(EVENT_SYNTAX_ERROR);
            }

            throw e;
        }
    }

    private IRubyObject syntaxError(ThreadContext context, MarkedYamlEngineException e) {
        Mark mark = e.getProblemMark().get();

        parser = null;
        errorLine = mark.getLine() + 1;
        errorColumn = mark.getColumn() + 1;
        errorOffset = mark.getIndex();
        errorProblem = e.getProblem();
        errorContext = e.getContext();

        return context.runtime.newFixnum(EVENT_SYNTAX_ERROR);
    }

    private static int eventType(Event event) {
        switch (event.getEventId()) {
            case StreamStart: return EVENT_STREAM_START;
            case StreamEnd: return EVENT_STREAM_END;
            case DocumentStart: return EVENT_DOCUMENT_START;
            case DocumentEnd: return EVENT_DOCUMENT_END;
            case Alias: return EVENT_ALIAS;
            case Scalar: return EVENT_SCALAR;
            case SequenceStart: return EVENT_SEQUENCE_START;
            case SequenceEnd: return EVENT_SEQUENCE_END;
            case MappingStart: return EVENT_MAPPING_START;
            case MappingEnd: return EVENT_MAPPING_END;
            default: return EVENT_NONE;
        }
    }

    private static IRubyObject string(ThreadContext context, String value) {
        if (value == null) return context.nil;

        return RubyString.newString(context.runtime, new ByteList(RubyEncoding.encodeUTF8(value), UTF8Encoding.INSTANCE));
    }

    private static IRubyObject string(ThreadContext context, Optional<String> value) {
        return string(context, value.orElse(null));
    }

    private static IRubyObject anchor(ThreadContext context, Optional<Anchor> value) {
        return string(context, value.map(Anchor::getValue).orElse(null));
    }

    private Mark startMark() {
        return event.getStartMark().orElseThrow(RuntimeException::new);
    }

    private Mark endMark() {
        return event.getEndMark().orElseThrow(RuntimeException::new);
    }

    @JRubyMethod(name = "_start_line", visibility = Visibility.PRIVATE)
    public IRubyObject start_line(ThreadContext context) {
        return context.runtime.newFixnum(startMark().getLine());
    }

    @JRubyMethod(name = "_start_column", visibility = Visibility.PRIVATE)
    public IRubyObject start_column(ThreadContext context) {
        return context.runtime.newFixnum(startMark().getColumn());
    }

    @JRubyMethod(name = "_end_line", visibility = Visibility.PRIVATE)
    public IRubyObject end_line(ThreadContext context) {
        return context.runtime.newFixnum(endMark().getLine());
    }

    @JRubyMethod(name = "_end_column", visibility = Visibility.PRIVATE)
    public IRubyObject end_column(ThreadContext context) {
        return context.runtime.newFixnum(endMark().getColumn());
    }

    // The mark is where the next event starts, or the last one when there
    // are no more.  Looking ahead can run into a syntax error, which is kept
    // for _next_event to report.
    private Mark mark() {
        Event event = null;

        if (parser != null) {
            event = this.event;

            if (peekFailure == null) {
                try {
                    if (parser.hasNext()) event = parser.peekEvent();
                } catch (YamlEngineException e) {
                    peekFailure = e;
                }
            }
        }

        return event == null ? null : event.getStartMark().orElseThrow(RuntimeException::new);
    }

    @JRubyMethod(name = "_mark_index", visibility = Visibility.PRIVATE)
    public IRubyObject mark_index(ThreadContext context) {
        return context.runtime.newFixnum(0);
    }

    @JRubyMethod(name = "_mark_line", visibility = Visibility.PRIVATE)
    public IRubyObject mark_line(ThreadContext context) {
        Mark mark = mark();

        return context.runtime.newFixnum(mark == null ? 0 : mark.getLine());
    }

    @JRubyMethod(name = "_mark_column", visibility = Visibility.PRIVATE)
    public IRubyObject mark_column(ThreadContext context) {
        Mark mark = mark();

        return context.runtime.newFixnum(mark == null ? 0 : mark.getColumn());
    }

    @JRubyMethod(name = "_error_line", visibility = Visibility.PRIVATE)
    public IRubyObject error_line(ThreadContext context) {
        return context.runtime.newFixnum(errorLine);
    }

    @JRubyMethod(name = "_error_column", visibility = Visibility.PRIVATE)
    public IRubyObject error_column(ThreadContext context) {
        return context.runtime.newFixnum(errorColumn);
    }

    @JRubyMethod(name = "_error_offset", visibility = Visibility.PRIVATE)
    public IRubyObject error_offset(ThreadContext context) {
        return context.runtime.newFixnum(errorOffset);
    }

    @JRubyMethod(name = "_error_problem", visibility = Visibility.PRIVATE)
    public IRubyObject error_problem(ThreadContext context) {
        return string(context, errorProblem);
    }

    @JRubyMethod(name = "_error_context", visibility = Visibility.PRIVATE)
    public IRubyObject error_context(ThreadContext context) {
        return string(context, errorContext);
    }

    @JRubyMethod(name = "_stream_encoding", visibility = Visibility.PRIVATE)
    public IRubyObject stream_encoding(ThreadContext context) {
        return context.runtime.newFixnum(YAML_ANY_ENCODING.ordinal());
    }

    @JRubyMethod(name = "_document_has_version", visibility = Visibility.PRIVATE)
    public IRubyObject document_has_version(ThreadContext context) {
        return context.runtime.newBoolean(((DocumentStartEvent) event).getSpecVersion().isPresent());
    }

    @JRubyMethod(name = "_document_version_major", visibility = Visibility.PRIVATE)
    public IRubyObject document_version_major(ThreadContext context) {
        return context.runtime.newFixnum(((DocumentStartEvent) event).getSpecVersion().get().getMajor());
    }

    @JRubyMethod(name = "_document_version_minor", visibility = Visibility.PRIVATE)
    public IRubyObject document_version_minor(ThreadContext context) {
        return context.runtime.newFixnum(((DocumentStartEvent) event).getSpecVersion().get().getMinor());
    }

    private List<Map.Entry<String, String>> tagDirectives() {
        if (tagDirectives == null) {
            Map<String, String> tags = ((DocumentStartEvent) event).getTags();

            tagDirectives = tags == null ? new ArrayList<>() : new ArrayList<>(tags.entrySet());
        }

        return tagDirectives;
    }

    @JRubyMethod(name = "_document_tag_directive_count", visibility = Visibility.PRIVATE)
    public IRubyObject document_tag_directive_count(ThreadContext context) {
        return context.runtime.newFixnum(tagDirectives().size());
    }

    @JRubyMethod(name = "_document_tag_directive_handle", visibility = Visibility.PRIVATE)
    public IRubyObject document_tag_directive_handle(ThreadContext context, IRubyObject index) {
        return string(context, tagDirectives().get(RubyNumeric.num2int(index)).getKey());
    }

    @JRubyMethod(name = "_document_tag_directive_prefix", visibility = Visibility.PRIVATE)
    public IRubyObject document_tag_directive_prefix(ThreadContext context, IRubyObject index) {
        return string(context, tagDirectives().get(RubyNumeric.num2int(index)).getValue());
    }

    @JRubyMethod(name = "_document_start_implicit", visibility = Visibility.PRIVATE)
    public IRubyObject document_start_implicit(ThreadContext context) {
        return context.runtime.newBoolean(!((DocumentStartEvent) event).isExplicit());
    }

    @JRubyMethod(name = "_document_end_implicit", visibility = Visibility.PRIVATE)
    public IRubyObject document_end_implicit(ThreadContext context) {
        return context.runtime.newBoolean(!((DocumentEndEvent) event).isExplicit());
    }

    @JRubyMethod(name = "_alias_anchor", visibility = Visibility.PRIVATE)
    public IRubyObject alias_anchor(ThreadContext context) {
        return anchor(context, ((AliasEvent) event).getAnchor());
    }

    @JRubyMethod(name = "_scalar_value", visibility = Visibility.PRIVATE)
    public IRubyObject scalar_value(ThreadContext context) {
        return string(context, ((ScalarEvent) event).getValue());
    }

    @JRubyMethod(name = "_scalar_anchor", visibility = Visibility.PRIVATE)
    public IRubyObject scalar_anchor(ThreadContext context) {
        return anchor(context, ((ScalarEvent) event).getAnchor());
    }

    @JRubyMethod(name = "_scalar_tag", visibility = Visibility.PRIVATE)
    public IRubyObject scalar_tag(ThreadContext context) {
        return string(context, ((ScalarEvent) event).getTag());
    }

    @JRubyMethod(name = "_scalar_plain_implicit", visibility = Visibility.PRIVATE)
    public IRubyObject scalar_plain_implicit(ThreadContext context) {
        return context.runtime.newBoolean(((ScalarEvent) event).getImplicit().canOmitTagInPlainScalar());
    }

    @JRubyMethod(name = "_scalar_quoted_implicit", visibility = Visibility.PRIVATE)
    public IRubyObject scalar_quoted_implicit(ThreadContext context) {
        return context.runtime.newBoolean(((ScalarEvent) event).getImplicit().canOmitTagInNonPlainScalar());
    }

    @JRubyMethod(name = "_scalar_style", visibility = Visibility.PRIVATE)
    public IRubyObject scalar_style(ThreadContext context) {
        return context.runtime.newFixnum(translateStyle(((ScalarEvent) event).getScalarStyle()));
    }

    @JRubyMethod(name = "_sequence_anchor", visibility = Visibility.PRIVATE)
    public IRubyObject sequence_anchor(ThreadContext context) {
        return anchor(context, ((SequenceStartEvent) event).getAnchor());
    }

    @JRubyMethod(name = "_sequence_tag", visibility = Visibility.PRIVATE)
    public IRubyObject sequence_tag(ThreadContext context) {
        return string(context, ((SequenceStartEvent) event).getTag());
    }

    @JRubyMethod(name = "_sequence_implicit", visibility = Visibility.PRIVATE)
    public IRubyObject sequence_implicit(ThreadContext context) {
        return context.runtime.newBoolean(((SequenceStartEvent) event).isImplicit());
    }

    @JRubyMethod(name = "_sequence_style", visibility = Visibility.PRIVATE)
    public IRubyObject sequence_style(ThreadContext context) {
        return context.runtime.newFixnum(translateFlowStyle(((SequenceStartEvent) event).getFlowStyle()));
    }

    @JRubyMethod(name = "_mapping_anchor", visibility = Visibility.PRIVATE)
    public IRubyObject mapping_anchor(ThreadContext context) {
        return anchor(context, ((MappingStartEvent) event).getAnchor());
    }

    @JRubyMethod(name = "_mapping_tag", visibility = Visibility.PRIVATE)
    public IRubyObject mapping_tag(ThreadContext context) {
        return string(context, ((MappingStartEvent) event).getTag());
    }

    @JRubyMethod(name = "_mapping_implicit", visibility = Visibility.PRIVATE)
    public IRubyObject mapping_implicit(ThreadContext context) {
        return context.runtime.newBoolean(((MappingStartEvent) event).isImplicit());
    }

    @JRubyMethod(name = "_mapping_style", visibility = Visibility.PRIVATE)
    public IRubyObject mapping_style(ThreadContext context) {
        return context.runtime.newFixnum(translateFlowStyle(((MappingStartEvent) event).getFlowStyle()));
    }

    private static int translateStyle(ScalarStyle style) {
        if (style == null) return 0; // any

        switch (style) {
            case PLAIN: return 1; // plain
            case SINGLE_QUOTED: return 2; // single-quoted
            case DOUBLE_QUOTED: return 3; // double-quoted
            case LITERAL: return 4; // literal
            case FOLDED: return 5; // folded
            default: return 0; // any
        }
    }
    
    private static int translateFlowStyle(FlowStyle flowStyle) {
        switch (flowStyle) {
            case AUTO: return 0;
            case BLOCK: return 1;
            case FLOW:
            default: return 2;
        }
    }

    @JRubyMethod(name = "code_point_limit=")
    public IRubyObject code_point_limit_set(IRubyObject limit) {
        loadSettingsBuilder.setCodePointLimit(limit.convertToInteger().getIntValue());

        return limit;
    }

    @JRubyMethod(name = CODE_POINT_LIMIT)
    public IRubyObject code_point_limit(ThreadContext context) {
        return context.runtime.newFixnum(buildSettings().getCodePointLimit());
    }

    // class-level accessors for default values

    @JRubyMethod(name = "code_point_limit=", meta = true)
    public static IRubyObject code_point_limit_set(ThreadContext context, IRubyObject self, IRubyObject limit) {
        int codePointLimit = RubyNumeric.num2int(limit);

        if (codePointLimit <= 0) {
            throw context.runtime.newRangeError("code_point_limit must be positive");
        }

        self.getInternalVariables().setInternalVariable(CODE_POINT_LIMIT, limit);

        return limit;
    }

    @JRubyMethod(name = CODE_POINT_LIMIT, meta = true)
    public static IRubyObject code_point_limit(ThreadContext context, IRubyObject self) {
        return (IRubyObject) self.getInternalVariables().getInternalVariable(CODE_POINT_LIMIT);
    }

    private LoadSettings buildSettings() {
        return loadSettingsBuilder.build();
    }

    private Reader input;
    private Parser parser;
    private Event event;
    private List<Map.Entry<String, String>> tagDirectives;
    private YamlEngineException peekFailure;
    private int errorLine;
    private int errorColumn;
    private int errorOffset;
    private String errorProblem;
    private String errorContext;
    private final LoadSettingsBuilder loadSettingsBuilder;
}
