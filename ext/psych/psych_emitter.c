#include <psych.h>

#ifndef PSYCH_USE_LIBFYAML

#if !defined(RARRAY_CONST_PTR)
#define RARRAY_CONST_PTR(s) (const VALUE *)RARRAY_PTR(s)
#endif
#if !defined(RARRAY_AREF)
#define RARRAY_AREF(a, i) RARRAY_CONST_PTR(a)[i]
#endif

VALUE cPsychEmitter;
static ID id_io;
static ID id_write;
static ID id_line_width;
static ID id_indentation;
static ID id_canonical;

/* libyaml calls the output's #write in the middle of an event, so #write can
 * call back into the same emitter, and libyaml would then process and free
 * the event the outer call is still working on.  #write is the only place
 * Ruby code runs inside libyaml, so keep a flag around it to reject such a
 * call. */
typedef struct {
    yaml_emitter_t yaml_emitter;
    int writing;
} psych_emitter_t;

static void emit(psych_emitter_t * emitter, yaml_event_t * event)
{
    if (emitter->writing) {
        yaml_event_delete(event);
        rb_raise(rb_const_get(mPsych, rb_intern("Exception")),
                "emitter is already emitting, it cannot be reused from the output's write");
    }
    if(!yaml_emitter_emit(&emitter->yaml_emitter, event))
        rb_raise(rb_eRuntimeError, "%s", emitter->yaml_emitter.problem);
}

static void mark(void * ptr)
{
    psych_emitter_t * emitter = (psych_emitter_t *)ptr;

    if(emitter->yaml_emitter.write_handler_data)
        rb_gc_mark((VALUE)emitter->yaml_emitter.write_handler_data);
}

static void dealloc(void * ptr)
{
    psych_emitter_t * emitter;

    emitter = (psych_emitter_t *)ptr;
    yaml_emitter_delete(&emitter->yaml_emitter);
    xfree(emitter);
}

#if 0
static size_t memsize(const void *ptr)
{
    const psych_emitter_t *emitter = ptr;
    /* TODO: calculate emitter's size */
    return 0;
}
#endif

static const rb_data_type_t psych_emitter_type = {
    "Psych/emitter",
    {mark, dealloc, 0,},
    0, 0,
#ifdef RUBY_TYPED_FREE_IMMEDIATELY
    RUBY_TYPED_FREE_IMMEDIATELY,
#endif
};

struct writer_args {
    VALUE io;
    VALUE str;
    int wrote;
};

static VALUE writer_body(VALUE ptr)
{
    struct writer_args * args = (struct writer_args *)ptr;

    args->wrote = NUM2INT(rb_funcall(args->io, id_write, 1, args->str));

    return Qnil;
}

static VALUE writer_ensure(VALUE ptr)
{
    psych_emitter_t * emitter = (psych_emitter_t *)ptr;

    emitter->writing = 0;

    return Qnil;
}

static int writer(void *ctx, unsigned char *buffer, size_t size)
{
    VALUE self = (VALUE)ctx;
    psych_emitter_t * emitter;
    struct writer_args args;

    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    args.io  = rb_attr_get(self, id_io);
    args.str = rb_enc_str_new((const char *)buffer, (rb_len_t)size, rb_utf8_encoding());

    emitter->writing = 1;
    rb_ensure(writer_body, (VALUE)&args, writer_ensure, (VALUE)emitter);

    return args.wrote;
}

static VALUE allocate(VALUE klass)
{
    psych_emitter_t * emitter;
    VALUE obj = TypedData_Make_Struct(klass, psych_emitter_t, &psych_emitter_type, emitter);

    yaml_emitter_initialize(&emitter->yaml_emitter);
    yaml_emitter_set_unicode(&emitter->yaml_emitter, 1);
    yaml_emitter_set_indent(&emitter->yaml_emitter, 2);

    return obj;
}

/* call-seq: Psych::Emitter.new(io, options = Psych::Emitter::OPTIONS)
 *
 * Create a new Psych::Emitter that writes to +io+.
 */
static VALUE initialize(int argc, VALUE *argv, VALUE self)
{
    psych_emitter_t * emitter;
    VALUE io, options;
    VALUE line_width;
    VALUE indent;
    VALUE canonical;

    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    if (rb_scan_args(argc, argv, "11", &io, &options) == 2) {
        line_width = rb_funcall(options, id_line_width, 0);
        indent     = rb_funcall(options, id_indentation, 0);
        canonical  = rb_funcall(options, id_canonical, 0);

        yaml_emitter_set_width(&emitter->yaml_emitter, NUM2INT(line_width));
        yaml_emitter_set_indent(&emitter->yaml_emitter, NUM2INT(indent));
        yaml_emitter_set_canonical(&emitter->yaml_emitter, Qtrue == canonical ? 1 : 0);
    }

    rb_ivar_set(self, id_io, io);
    yaml_emitter_set_output(&emitter->yaml_emitter, writer, (void *)self);

    return self;
}

/* call-seq: emitter.start_stream(encoding)
 *
 * Start a stream emission with +encoding+
 *
 * See Psych::Handler#start_stream
 */
static VALUE start_stream(VALUE self, VALUE encoding)
{
    psych_emitter_t * emitter;
    yaml_event_t event;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);
    Check_Type(encoding, T_FIXNUM);

    if(!yaml_stream_start_event_initialize(&event, (yaml_encoding_t)NUM2INT(encoding)))
        rb_raise(rb_eRuntimeError, "failed to initialize stream start event");

    emit(emitter, &event);

    return self;
}

/* call-seq: emitter.end_stream
 *
 * End a stream emission
 *
 * See Psych::Handler#end_stream
 */
static VALUE end_stream(VALUE self)
{
    psych_emitter_t * emitter;
    yaml_event_t event;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    if(!yaml_stream_end_event_initialize(&event))
        rb_raise(rb_eRuntimeError, "failed to initialize stream end event");

    emit(emitter, &event);

    return self;
}

struct start_document_data {
    VALUE self;
    VALUE version;
    VALUE tags;
    VALUE imp;

    yaml_tag_directive_t * head;
};

static VALUE start_document_try(VALUE d)
{
    struct start_document_data * data = (struct start_document_data *)d;
    VALUE self = data->self;
    VALUE version = data->version;
    VALUE tags = data->tags;
    VALUE imp = data->imp;

    psych_emitter_t * emitter;
    yaml_tag_directive_t * tail = NULL;
    yaml_event_t event;
    yaml_version_directive_t version_directive;
    yaml_version_directive_t * version_ptr = NULL;
    VALUE strings = Qnil;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    Check_Type(version, T_ARRAY);

    if(RARRAY_LEN(version) > 0) {
        VALUE major = rb_ary_entry(version, (long)0);
        VALUE minor = rb_ary_entry(version, (long)1);

        version_directive.major = NUM2INT(major);
        version_directive.minor = NUM2INT(minor);
        version_ptr = &version_directive;
    }

    if(RTEST(tags)) {
        rb_len_t i = 0;
        rb_len_t len;
        rb_len_t count;
        rb_encoding * encoding = rb_utf8_encoding();

        Check_Type(tags, T_ARRAY);

        len = RARRAY_LEN(tags);
        strings = rb_ary_new_capa(len * 2);

        /* Convert every tag before taking any pointer: to_str can run
         * arbitrary code, and the converted strings must stay reachable. */
        for(i = 0; i < len && i < RARRAY_LEN(tags); i++) {
            VALUE tuple = RARRAY_AREF(tags, i);
            VALUE name;
            VALUE value;

            Check_Type(tuple, T_ARRAY);

            if(RARRAY_LEN(tuple) < 2) {
                rb_raise(rb_eRuntimeError, "tag tuple must be of length 2");
            }

            name  = RARRAY_AREF(tuple, 0);
            value = RARRAY_AREF(tuple, 1);
            StringValue(name);
            StringValue(value);
            rb_ary_push(strings, rb_str_export_to_enc(name, encoding));
            rb_ary_push(strings, rb_str_export_to_enc(value, encoding));
        }

        count = RARRAY_LEN(strings) / 2;
        data->head = xcalloc((size_t)count, sizeof(yaml_tag_directive_t));
        tail = data->head;

        for(i = 0; i < count; i++) {
            VALUE name = RARRAY_AREF(strings, i * 2);
            VALUE value = RARRAY_AREF(strings, i * 2 + 1);

            tail->handle = (yaml_char_t *)StringValueCStr(name);
            tail->prefix = (yaml_char_t *)StringValueCStr(value);

            tail++;
        }
    }

    if(!yaml_document_start_event_initialize(
            &event,
            version_ptr,
            data->head,
            tail,
            imp ? 1 : 0
            )) {
        rb_raise(rb_eRuntimeError, "failed to initialize document start event");
    }
    RB_GC_GUARD(strings);

    emit(emitter, &event);

    return self;
}

static VALUE start_document_ensure(VALUE d)
{
    struct start_document_data * data = (struct start_document_data *)d;

    xfree(data->head);

    return Qnil;
}

/* call-seq: emitter.start_document(version, tags, implicit)
 *
 * Start a document emission with YAML +version+, +tags+, and an +implicit+
 * start.
 *
 * See Psych::Handler#start_document
 */
static VALUE start_document(VALUE self, VALUE version, VALUE tags, VALUE imp)
{
    struct start_document_data data = {
        .self = self,
        .version = version,
        .tags = tags,
        .imp = imp,

        .head = NULL,
    };

    return rb_ensure(start_document_try, (VALUE)&data, start_document_ensure, (VALUE)&data);
}

/* call-seq: emitter.end_document(implicit)
 *
 * End a document emission with an +implicit+ ending.
 *
 * See Psych::Handler#end_document
 */
static VALUE end_document(VALUE self, VALUE imp)
{
    psych_emitter_t * emitter;
    yaml_event_t event;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    if(!yaml_document_end_event_initialize(&event, imp ? 1 : 0))
        rb_raise(rb_eRuntimeError, "failed to initialize document end event");

    emit(emitter, &event);

    return self;
}

/* call-seq: emitter.scalar(value, anchor, tag, plain, quoted, style)
 *
 * Emit a scalar with +value+, +anchor+, +tag+, and a +plain+ or +quoted+
 * string type with +style+.
 *
 * See Psych::Handler#scalar
 */
static VALUE scalar(
        VALUE self,
        VALUE value,
        VALUE anchor,
        VALUE tag,
        VALUE plain,
        VALUE quoted,
        VALUE style
        ) {
    psych_emitter_t * emitter;
    yaml_event_t event;
    rb_encoding *encoding;
    int scalar_style = NUM2INT(style);
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    Check_Type(value, T_STRING);

    encoding = rb_utf8_encoding();

    value = rb_str_export_to_enc(value, encoding);

    if(!NIL_P(anchor)) {
        Check_Type(anchor, T_STRING);
        anchor = rb_str_export_to_enc(anchor, encoding);
    }

    if(!NIL_P(tag)) {
        Check_Type(tag, T_STRING);
        tag = rb_str_export_to_enc(tag, encoding);
    }

    const char *value_ptr = StringValuePtr(value);
    if(!yaml_scalar_event_initialize(
            &event,
            (yaml_char_t *)(NIL_P(anchor) ? NULL : StringValueCStr(anchor)),
            (yaml_char_t *)(NIL_P(tag) ? NULL : StringValueCStr(tag)),
            (yaml_char_t*)value_ptr,
            RSTRING_LENINT(value),
            plain ? 1 : 0,
            quoted ? 1 : 0,
            (yaml_scalar_style_t)scalar_style
            )) {
        rb_raise(rb_eRuntimeError, "failed to initialize scalar event");
    }

    emit(emitter, &event);

    return self;
}

/* call-seq: emitter.start_sequence(anchor, tag, implicit, style)
 *
 * Start emitting a sequence with +anchor+, a +tag+, +implicit+ sequence
 * start and end, along with +style+.
 *
 * See Psych::Handler#start_sequence
 */
static VALUE start_sequence(
        VALUE self,
        VALUE anchor,
        VALUE tag,
        VALUE implicit,
        VALUE style
        ) {
    psych_emitter_t * emitter;
    yaml_event_t event;
    int sequence_style = NUM2INT(style);

    rb_encoding * encoding = rb_utf8_encoding();

    if(!NIL_P(anchor)) {
        Check_Type(anchor, T_STRING);
        anchor = rb_str_export_to_enc(anchor, encoding);
    }

    if(!NIL_P(tag)) {
        Check_Type(tag, T_STRING);
        tag = rb_str_export_to_enc(tag, encoding);
    }

    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    if(!yaml_sequence_start_event_initialize(
            &event,
            (yaml_char_t *)(NIL_P(anchor) ? NULL : StringValueCStr(anchor)),
            (yaml_char_t *)(NIL_P(tag) ? NULL : StringValueCStr(tag)),
            implicit ? 1 : 0,
            (yaml_sequence_style_t)sequence_style
            )) {
        rb_raise(rb_eRuntimeError, "failed to initialize sequence start event");
    }

    emit(emitter, &event);

    return self;
}

/* call-seq: emitter.end_sequence
 *
 * End sequence emission.
 *
 * See Psych::Handler#end_sequence
 */
static VALUE end_sequence(VALUE self)
{
    psych_emitter_t * emitter;
    yaml_event_t event;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    if(!yaml_sequence_end_event_initialize(&event))
        rb_raise(rb_eRuntimeError, "failed to initialize sequence end event");

    emit(emitter, &event);

    return self;
}

/* call-seq: emitter.start_mapping(anchor, tag, implicit, style)
 *
 * Start emitting a YAML map with +anchor+, +tag+, an +implicit+ start
 * and end, and +style+.
 *
 * See Psych::Handler#start_mapping
 */
static VALUE start_mapping(
        VALUE self,
        VALUE anchor,
        VALUE tag,
        VALUE implicit,
        VALUE style
        ) {
    psych_emitter_t * emitter;
    yaml_event_t event;
    rb_encoding *encoding;
    int mapping_style = NUM2INT(style);

    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    encoding = rb_utf8_encoding();

    if(!NIL_P(anchor)) {
        Check_Type(anchor, T_STRING);
        anchor = rb_str_export_to_enc(anchor, encoding);
    }

    if(!NIL_P(tag)) {
        Check_Type(tag, T_STRING);
        tag = rb_str_export_to_enc(tag, encoding);
    }

    if(!yaml_mapping_start_event_initialize(
            &event,
            (yaml_char_t *)(NIL_P(anchor) ? NULL : StringValueCStr(anchor)),
            (yaml_char_t *)(NIL_P(tag) ? NULL : StringValueCStr(tag)),
            implicit ? 1 : 0,
            (yaml_mapping_style_t)mapping_style
            )) {
        rb_raise(rb_eRuntimeError, "failed to initialize mapping start event");
    }

    emit(emitter, &event);

    return self;
}

/* call-seq: emitter.end_mapping
 *
 * Emit the end of a mapping.
 *
 * See Psych::Handler#end_mapping
 */
static VALUE end_mapping(VALUE self)
{
    psych_emitter_t * emitter;
    yaml_event_t event;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    if(!yaml_mapping_end_event_initialize(&event))
        rb_raise(rb_eRuntimeError, "failed to initialize mapping end event");

    emit(emitter, &event);

    return self;
}

/* call-seq: emitter.alias(anchor)
 *
 * Emit an alias with +anchor+.
 *
 * See Psych::Handler#alias
 */
static VALUE alias(VALUE self, VALUE anchor)
{
    psych_emitter_t * emitter;
    yaml_event_t event;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    if(!NIL_P(anchor)) {
        Check_Type(anchor, T_STRING);
        anchor = rb_str_export_to_enc(anchor, rb_utf8_encoding());
    }

    if(!yaml_alias_event_initialize(
            &event,
            (yaml_char_t *)(NIL_P(anchor) ? NULL : StringValueCStr(anchor))
            )) {
        rb_raise(rb_eRuntimeError, "failed to initialize alias event");
    }

    emit(emitter, &event);

    return self;
}

/* call-seq: emitter.canonical = true
 *
 * Set the output style to canonical, or not.
 */
static VALUE set_canonical(VALUE self, VALUE style)
{
    psych_emitter_t * emitter;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    yaml_emitter_set_canonical(&emitter->yaml_emitter, Qtrue == style ? 1 : 0);

    return style;
}

/* call-seq: emitter.canonical
 *
 * Get the output style, canonical or not.
 */
static VALUE canonical(VALUE self)
{
    psych_emitter_t * emitter;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    return (emitter->yaml_emitter.canonical == 0) ? Qfalse : Qtrue;
}

/* call-seq: emitter.indentation = level
 *
 * Set the indentation level to +level+.  The level must be less than 10 and
 * greater than 1.
 */
static VALUE set_indentation(VALUE self, VALUE level)
{
    psych_emitter_t * emitter;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    yaml_emitter_set_indent(&emitter->yaml_emitter, NUM2INT(level));

    return level;
}

/* call-seq: emitter.indentation
 *
 * Get the indentation level.
 */
static VALUE indentation(VALUE self)
{
    psych_emitter_t * emitter;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    return INT2NUM(emitter->yaml_emitter.best_indent);
}

/* call-seq: emitter.line_width
 *
 * Get the preferred line width.
 */
static VALUE line_width(VALUE self)
{
    psych_emitter_t * emitter;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    return INT2NUM(emitter->yaml_emitter.best_width);
}

/* call-seq: emitter.line_width = width
 *
 * Set the preferred line with to +width+.
 */
static VALUE set_line_width(VALUE self, VALUE width)
{
    psych_emitter_t * emitter;
    TypedData_Get_Struct(self, psych_emitter_t, &psych_emitter_type, emitter);

    yaml_emitter_set_width(&emitter->yaml_emitter, NUM2INT(width));

    return width;
}

void Init_psych_emitter(void)
{
#undef rb_intern
    VALUE psych     = rb_define_module("Psych");
    VALUE handler   = rb_define_class_under(psych, "Handler", rb_cObject);
    cPsychEmitter   = rb_define_class_under(psych, "Emitter", handler);

    rb_define_alloc_func(cPsychEmitter, allocate);

    rb_define_method(cPsychEmitter, "initialize", initialize, -1);
    rb_define_method(cPsychEmitter, "start_stream", start_stream, 1);
    rb_define_method(cPsychEmitter, "end_stream", end_stream, 0);
    rb_define_method(cPsychEmitter, "start_document", start_document, 3);
    rb_define_method(cPsychEmitter, "end_document", end_document, 1);
    rb_define_method(cPsychEmitter, "scalar", scalar, 6);
    rb_define_method(cPsychEmitter, "start_sequence", start_sequence, 4);
    rb_define_method(cPsychEmitter, "end_sequence", end_sequence, 0);
    rb_define_method(cPsychEmitter, "start_mapping", start_mapping, 4);
    rb_define_method(cPsychEmitter, "end_mapping", end_mapping, 0);
    rb_define_method(cPsychEmitter, "alias", alias, 1);
    rb_define_method(cPsychEmitter, "canonical", canonical, 0);
    rb_define_method(cPsychEmitter, "canonical=", set_canonical, 1);
    rb_define_method(cPsychEmitter, "indentation", indentation, 0);
    rb_define_method(cPsychEmitter, "indentation=", set_indentation, 1);
    rb_define_method(cPsychEmitter, "line_width", line_width, 0);
    rb_define_method(cPsychEmitter, "line_width=", set_line_width, 1);

    id_io          = rb_intern("io");
    id_write       = rb_intern("write");
    id_line_width  = rb_intern("line_width");
    id_indentation = rb_intern("indentation");
    id_canonical   = rb_intern("canonical");
}

#endif /* PSYCH_USE_LIBFYAML */
