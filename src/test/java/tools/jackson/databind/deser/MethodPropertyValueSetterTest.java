package tools.jackson.databind.deser;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.annotation.*;

import tools.jackson.databind.*;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonPOJOBuilder;
import tools.jackson.databind.deser.impl.MethodProperty;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.testutil.DatabindTestUtil;

import static org.junit.jupiter.api.Assertions.*;

// Tests for MethodProperty.withValueSetter
public class MethodPropertyValueSetterTest extends DatabindTestUtil
{
    static class Bean {
        int setterCalls;
        String value;

        public Object field;

        public void setValue(String v) { ++setterCalls; value = v; }
    }

    // properties before creator parameters are buffered, then set explicitly
    static class CreatorBean extends Bean {
        @JsonCreator
        CreatorBean(@JsonProperty("id") int id) { }
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, defaultImpl = Void.class)
    static class Pet { }

    static class SkipBean {
        @JsonSetter(nulls = Nulls.SKIP)
        public Pet pet = new Pet();
    }

    static class Outer {
        @JsonUnwrapped(prefix = "in.")
        public Bean inner;
    }

    @JsonDeserialize(builder = Built.Builder.class)
    static class Built {
        final String value;

        Built(String value) { this.value = value; }

        @JsonPOJOBuilder(withPrefix = "set")
        static class Builder {
            String value;

            public void setValue(String v) { value = v; }

            public Built build() { return new Built(value); }
        }
    }

    @JsonDeserialize(builder = Fluent.Builder.class)
    static class Fluent {
        final String value;

        Fluent(String value) { this.value = value; }

        @JsonPOJOBuilder
        static class Builder {
            String value;

            // returns another instance: result must be used
            public Builder withValue(String v) {
                Builder b = new Builder();
                b.value = v;
                return b;
            }

            public Fluent build() { return new Fluent(value); }
        }
    }

    // Stand-in for an optimizer installing generated setters
    static class ValueSetterModifier extends ValueDeserializerModifier
    {
        final List<String> calls = new ArrayList<>();
        final List<String> rejected = new ArrayList<>();
        boolean decline;
        Exception failure;

        @Override
        public BeanDeserializerBuilder updateBuilder(DeserializationConfig config,
                BeanDescription.Supplier beanDesc, BeanDeserializerBuilder builder)
        {
            List<SettableBeanProperty> props = new ArrayList<>();
            builder.getProperties().forEachRemaining(props::add);
            for (SettableBeanProperty prop : props) {
                if (prop instanceof MethodProperty mp) {
                    try {
                        builder.addOrReplaceProperty(mp.withValueSetter(
                                (ctxt, bean, value) -> trySet(mp, bean, value)), true);
                    } catch (IllegalArgumentException e) {
                        rejected.add(mp.getName());
                    }
                }
            }
            return builder;
        }

        private boolean trySet(MethodProperty prop, Object bean, Object value) throws Exception {
            calls.add(prop.getName() + "=" + value);
            if (failure != null) {
                throw failure;
            }
            if (decline) {
                return false;
            }
            prop.getMember().setValue(bean, value);
            return true;
        }
    }

    private final ValueSetterModifier modifier = new ValueSetterModifier();

    @Test
    public void setterAndField() {
        Bean bean = read(Bean.class, """
                {"value":"a","field":"b"}""");
        assertEquals(List.of("value=a", "field=b"), modifier.calls);
        assertEquals("a", bean.value);
        assertEquals("b", bean.field);
        // once, by the value setter
        assertEquals(1, bean.setterCalls);
    }

    @Test
    public void declinedValueUsesDefaultAccess() {
        modifier.decline = true;
        Bean bean = read(Bean.class, """
                {"value":"a"}""");
        assertEquals(List.of("value=a"), modifier.calls);
        assertEquals("a", bean.value);
        assertEquals(1, bean.setterCalls);
    }

    @Test
    public void failureWrappedNotRetried() {
        modifier.failure = new IllegalArgumentException("bad");
        DatabindException e = assertThrows(DatabindException.class,
                () -> read(Bean.class, """
                        {"value":"a"}"""));
        verifyException(e, "bad");
        assertEquals("value", e.getPath().get(0).getPropertyName());
        assertSame(modifier.failure, e.getCause());
        assertEquals(List.of("value=a"), modifier.calls);
    }

    @Test
    public void bufferedValueSetExplicitly() {
        Bean bean = read(CreatorBean.class, """
                {"value":"a","id":1}""");
        assertEquals(List.of("value=a"), modifier.calls);
        assertEquals("a", bean.value);
    }

    @Test
    public void nullSkipped() {
        SkipBean bean = read(SkipBean.class, """
                {"pet":null}""");
        assertEquals(List.of(), modifier.calls);
        assertNotNull(bean.pet);
    }

    // null from type deserializer is assigned, not skipped
    @Test
    public void typedNullAssigned() {
        SkipBean bean = read(SkipBean.class, """
                {"pet":{}}""");
        assertEquals(List.of("pet=null"), modifier.calls);
        assertNull(bean.pet);
    }

    // renamed copy of unwrapped bean properties keeps the value setter
    @Test
    public void unwrappedWithPrefix() {
        Outer outer = read(Outer.class, """
                {"in.value":"a"}""");
        assertEquals("a", outer.inner.value);
        assertEquals(List.of("value=a", "inner=" + outer.inner), modifier.calls);
    }

    @Test
    public void builderWithVoidSetter() {
        Built built = read(Built.class, """
                {"value":"a"}""");
        assertEquals("a", built.value);
        assertEquals(List.of("value=a"), modifier.calls);
    }

    @Test
    public void builderWithFluentSetterRejected() {
        Fluent fluent = read(Fluent.class, """
                {"value":"a"}""");
        assertEquals("a", fluent.value);
        assertEquals(List.of("value"), modifier.rejected);
        assertEquals(List.of(), modifier.calls);
    }

    private <T> T read(Class<T> type, String json) {
        return jsonMapperBuilder()
                .addModule(new SimpleModule().setDeserializerModifier(modifier))
                .build()
                .readValue(json, type);
    }
}
