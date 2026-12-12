package tools.jackson.databind.ser;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import tools.jackson.databind.*;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.testutil.DatabindTestUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;

// Tests for overriding BeanPropertyWriter._getValue
public class BeanPropertyWriterGetValueTest extends DatabindTestUtil
{
    static class Bean {
        int getterCalls, hookCalls;

        private final String value;

        Bean(String value) { this.value = value; }

        @JsonInclude(JsonInclude.Include.NON_NULL)
        public String getValue() { ++getterCalls; return value; }
    }

    // Stand-in for a writer using a generated accessor
    static class AccessorWriter extends BeanPropertyWriter
    {
        AccessorWriter(BeanPropertyWriter base) { super(base); }

        @Override
        protected Object _getValue(Object bean) {
            Bean b = (Bean) bean;
            ++b.hookCalls;
            return b.getValue();
        }
    }

    static class AccessorModifier extends ValueSerializerModifier
    {
        BeanPropertyWriter writer;

        @Override
        public List<BeanPropertyWriter> changeProperties(SerializationConfig config,
                BeanDescription.Supplier beanDesc, List<BeanPropertyWriter> beanProperties)
        {
            if (beanDesc.getBeanClass() == Bean.class) {
                writer = new AccessorWriter(beanProperties.get(0));
                beanProperties.set(0, writer);
            }
            return beanProperties;
        }
    }

    private final AccessorModifier modifier = new AccessorModifier();

    @Test
    public void propertyValue() {
        assertWritten(JsonFormat.Shape.OBJECT, "x", """
                {"value":"x"}""");
    }

    @Test
    public void propertyNullSuppressed() {
        assertWritten(JsonFormat.Shape.OBJECT, null, "{}");
    }

    @Test
    public void elementValue() {
        assertWritten(JsonFormat.Shape.ARRAY, "x", """
                ["x"]""");
    }

    // entries cannot be suppressed in tabular output
    @Test
    public void elementNullNotSuppressed() {
        assertWritten(JsonFormat.Shape.ARRAY, null, "[null]");
    }

    @Test
    public void getReadsMemberDirectly() throws Exception {
        mapper(JsonFormat.Shape.OBJECT).writeValueAsString(new Bean("x"));
        Bean bean = new Bean("y");
        assertEquals("y", modifier.writer.get(bean));
        assertEquals(0, bean.hookCalls);
        assertEquals(1, bean.getterCalls);
    }

    private void assertWritten(JsonFormat.Shape shape, String value, String expected) {
        Bean bean = new Bean(value);
        assertEquals(expected, mapper(shape).writeValueAsString(bean));
        // read once, through the override only
        assertEquals(1, bean.hookCalls);
        assertEquals(1, bean.getterCalls);
    }

    private ObjectMapper mapper(JsonFormat.Shape shape) {
        return jsonMapperBuilder()
                .addModule(new SimpleModule().setSerializerModifier(modifier))
                .withConfigOverride(Bean.class,
                        o -> o.setFormat(JsonFormat.Value.forShape(shape)))
                .build();
    }
}
