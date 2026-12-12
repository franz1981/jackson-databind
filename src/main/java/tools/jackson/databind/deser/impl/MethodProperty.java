package tools.jackson.databind.deser.impl;

import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.*;
import tools.jackson.databind.deser.NullValueProvider;
import tools.jackson.databind.deser.SettableBeanProperty;
import tools.jackson.databind.introspect.*;
import tools.jackson.databind.jsontype.TypeDeserializer;
import tools.jackson.databind.util.Annotations;
import tools.jackson.databind.util.internal.UnreflectHandleSupplier;

import static java.lang.invoke.MethodType.methodType;

/**
 * This concrete sub-class implements property that is set
 * using a {@link MethodHandle} to the setter, which is either
 * a setter method or a field setter; or, optionally, using
 * a {@link ValueSetter} (see {@link #withValueSetter}).
 */
public sealed class MethodProperty
    extends SettableBeanProperty
{
    protected final AnnotatedMember _annotated;

    /**
     * Setter MethodHandle holder for modifying property value.
     */
    protected final SetterHolder _setter = new SetterHolder(methodType(void.class, Object.class, Object.class));
    /**
     * Setter MethodHandle holder for modifying property value and returning the modified bean.
     */
    protected final SetterHolder _setterReturn = new SetterHolder(methodType(Object.class, Object.class, Object.class));

    protected final boolean _skipNulls;

    public MethodProperty(BeanPropertyDefinition propDef,
            JavaType type, TypeDeserializer typeDeser,
            Annotations contextAnnotations, AnnotatedMember annotated)
    {
        super(propDef, type, typeDeser, contextAnnotations);
        _annotated = annotated;
        _skipNulls = NullsConstantProvider.isSkipper(_nullProvider);
    }

    protected MethodProperty(MethodProperty src, ValueDeserializer<?> deser,
            NullValueProvider nva) {
        super(src, deser, nva);
        _annotated = src._annotated;
        _skipNulls = NullsConstantProvider.isSkipper(nva);
    }

    protected MethodProperty(MethodProperty src, PropertyName newName) {
        super(src, newName);
        _annotated = src._annotated;
        _skipNulls = src._skipNulls;
    }

    // @since 3.4
    private MethodProperty(MethodProperty src) {
        super(src);
        _annotated = src._annotated;
        _skipNulls = src._skipNulls;
    }

    // Keep ordinary properties free of callback state. Optimizers that recognize
    // the exact MethodProperty class must delegate a bound assignment.
    private static final class Bound extends MethodProperty {
        private final ValueSetter setter;

        Bound(MethodProperty src, ValueSetter setter) {
            super(src);
            this.setter = setter;
        }

        Bound(Bound src, PropertyName name) {
            super(src, name);
            setter = src.setter;
        }

        Bound(Bound src, ValueDeserializer<?> deser, NullValueProvider nulls) {
            super(src, deser, nulls);
            setter = src.setter;
        }
    }

    @Override
    public SettableBeanProperty withName(PropertyName newName) {
        return this instanceof Bound b ? new Bound(b, newName)
                : new MethodProperty(this, newName);
    }

    @Override
    public SettableBeanProperty withValueDeserializer(ValueDeserializer<?> deser) {
        if (_valueDeserializer == deser) {
            return this;
        }
        // 07-May-2019, tatu: As per [databind#2303], must keep VD/NVP in-sync if they were
        NullValueProvider nvp = (_valueDeserializer == _nullProvider) ? deser : _nullProvider;
        return this instanceof Bound b ? new Bound(b, deser, nvp)
                : new MethodProperty(this, deser, nvp);
    }

    @Override
    public SettableBeanProperty withNullProvider(NullValueProvider nva) {
        return this instanceof Bound b ? new Bound(b, _valueDeserializer, nva)
                : new MethodProperty(this, _valueDeserializer, nva);
    }

    /**
     * Whether another component supplies the assignment for this property.
     * Optimizers must honor that assignment when accessing the bean.
     *
     * @since 3.4
     */
    public boolean hasValueSetter() {
        return this instanceof Bound;
    }

    /**
     * Fluent factory method for constructing a property that assigns values
     * using given {@link ValueSetter} instead of the default
     * {@link MethodHandle}-based access; all other handling (of nulls,
     * deserialization, failures) remains as is. Copies made of the returned
     * property (with different name, value deserializer or null provider)
     * retain the setter.
     *<p>
     * Only supported for fields and {@code void} setter methods, since
     * {@link ValueSetter} returns no result to use for "set-and-return" calls
     * (as needed by Builders).
     *
     * @param valueSetter Setter to use; or {@code null} for the default access
     *
     * @return Property that uses given setter: {@code this} if it already does
     *
     * @throws IllegalArgumentException if this property is set using
     *    a non-{@code void} method
     *
     * @since 3.4
     */
    public MethodProperty withValueSetter(ValueSetter valueSetter) {
        if ((this instanceof Bound b ? b.setter : null) == valueSetter) {
            return this;
        }
        if ((valueSetter != null) && (_annotated instanceof AnnotatedMethod am)
                && (am.getRawReturnType() != Void.TYPE)) {
            throw new IllegalArgumentException("Cannot use `ValueSetter` for "+this
                    +": setter method "+am.getFullName()+" is not `void`");
        }
        return valueSetter == null ? new MethodProperty(this) : new Bound(this, valueSetter);
    }

    @Override
    public void fixAccess(DeserializationConfig config) {
        _annotated.fixAccess(
                config.isEnabled(MapperFeature.OVERRIDE_PUBLIC_ACCESS_MODIFIERS));
    }

    /*
    /**********************************************************
    /* BeanProperty impl
    /**********************************************************
     */

    @Override
    public <A extends Annotation> A getAnnotation(Class<A> acls) {
        return (_annotated == null) ? null : _annotated.getAnnotation(acls);
    }

    @Override public AnnotatedMember getMember() {  return _annotated; }

    /*
    /**********************************************************
    /* Overridden methods
    /**********************************************************
     */

    @Override
    public void deserializeAndSet(JsonParser p, DeserializationContext ctxt,
            Object instance) throws JacksonException
    {
        Object value;
        if (p.hasToken(JsonToken.VALUE_NULL)) {
            if (_skipNulls) {
                return;
            }
            value = _nullProvider.getNullValue(ctxt);
        } else if (_valueTypeDeserializer == null) {
            value = _valueDeserializer.deserialize(p, ctxt);
            // 04-May-2018, tatu: [databind#2023] Coercion from String (mostly) can give null
            if (value == null) {
                if (_skipNulls) {
                    return;
                }
                value = _nullProvider.getNullValue(ctxt);
            }
        } else {
            value = _valueDeserializer.deserializeWithType(p, ctxt, _valueTypeDeserializer);
        }
        try {
            if (!(this instanceof Bound b) || !b.setter.trySet(ctxt, instance, value)) {
                _setter.get().invokeExact(instance, value);
            }
        } catch (Throwable e) {
            _throwAsJacksonE(p, e, value);
        }
    }

    @Override
    public Object deserializeSetAndReturn(JsonParser p,
    		DeserializationContext ctxt, Object instance) throws JacksonException
    {
        Object value;
        if (p.hasToken(JsonToken.VALUE_NULL)) {
            if (_skipNulls) {
                return instance;
            }
            value = _nullProvider.getNullValue(ctxt);
        } else if (_valueTypeDeserializer == null) {
            value = _valueDeserializer.deserialize(p, ctxt);
            // 04-May-2018, tatu: [databind#2023] Coercion from String (mostly) can give null
            if (value == null) {
                if (_skipNulls) {
                    return instance;
                }
                value = _nullProvider.getNullValue(ctxt);
            }
        } else {
            value = _valueDeserializer.deserializeWithType(p, ctxt, _valueTypeDeserializer);
        }
        try {
            if (this instanceof Bound b && b.setter.trySet(ctxt, instance, value)) {
                return instance;
            }
            Object result = _setterReturn.get().invokeExact(instance, value);
            return (result == null) ? instance : result;
        } catch (Throwable e) {
            _throwAsJacksonE(p, e, value);
            return null;
        }
    }

    @Override
    public final void set(DeserializationContext ctxt, Object instance, Object value)
        throws JacksonException
    {
        if (value == null) {
            if (_skipNulls) {
                return;
            }
        }
        try {
            if (!(this instanceof Bound b) || !b.setter.trySet(ctxt, instance, value)) {
                _setter.get().invokeExact(instance, value);
            }
        } catch (Throwable e) {
            _throwAsJacksonE(ctxt.getParser(), e, value);
        }
    }

    @Override
    public Object setAndReturn(DeserializationContext ctxt,
            Object instance, Object value) throws JacksonException
    {
        if (value == null) {
            if (_skipNulls) {
                return instance;
            }
        }
        try {
            if (this instanceof Bound b && b.setter.trySet(ctxt, instance, value)) {
                return instance;
            }
            Object result = _setterReturn.get().invokeExact(instance, value);
            return (result == null) ? instance : result;
        } catch (Throwable e) {
            _throwAsJacksonE(ctxt.getParser(), e, value);
            return null;
        }
    }

    class SetterHolder extends UnreflectHandleSupplier {
        SetterHolder(MethodType asType) {
            super(asType);
        }

        @Override
        protected MethodHandle unreflect() throws IllegalAccessException {
            if (_annotated instanceof AnnotatedMethod am) {
                return MethodHandles.lookup().unreflect(am.getAnnotated());
            } else {
                AnnotatedField af = (AnnotatedField) _annotated;
                return MethodHandles.lookup().unreflectSetter(af.getAnnotated());
            }
        }
    }
    /*
    /**********************************************************
    /* Helper types
    /**********************************************************
     */

    /**
     * Alternative to the default access for assigning property value,
     * such as code generated for the field or setter method.
     *
     * @see MethodProperty#withValueSetter
     *
     * @since 3.4
     */
    @FunctionalInterface
    public interface ValueSetter
    {
        /**
         * Method called to assign the value the default access would assign:
         * after deserialization and null handling (skipping, replacement), so
         * value may be {@code null} (and is boxed for primitive types).
         *<p>
         * If value cannot be assigned (for example, bean or value is not of
         * the expected type), method must return {@code false} before any
         * side effects: default access is then used instead, to assign the
         * value or report the problem.
         * Anything thrown is handled like an exception thrown by the setter
         * itself (default access is not tried).
         *
         * @param ctxt Context for the current deserialization
         * @param bean Bean instance to assign value to
         * @param value Value to assign
         *
         * @return {@code true} if value was assigned; {@code false} if not
         */
        boolean trySet(DeserializationContext ctxt, Object bean, Object value) throws Throwable;
    }
}
