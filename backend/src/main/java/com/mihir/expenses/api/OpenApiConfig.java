package com.mihir.expenses.api;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.swagger.v3.oas.models.media.Schema;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.util.*;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ResolvableType;
import org.springframework.lang.Nullable;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Makes the published description say what the JSON really is. The server always writes every field of a response record, so
 * all of them are "required"; a boxed number (Long, Integer, ...) or a field marked @Nullable can be null. Request records are
 * left alone: a caller may leave fields out, and the service reports what is missing.
 */
@Configuration
class OpenApiConfig {
    @Bean
    OpenApiCustomizer responseRecordsAreFullyPresent(ApplicationContext ctx) {
        return api -> {
            if (api.getComponents() == null || api.getComponents().getSchemas() == null) return;
            Set<Class<?>> in = new HashSet<>(), out = new HashSet<>();
            for (Object bean : ctx.getBeansWithAnnotation(RestController.class).values()) {
                for (Method m : ClassUtils.getUserClass(bean).getDeclaredMethods()) {
                    if (!Modifier.isPublic(m.getModifiers())) continue;
                    collect(ResolvableType.forMethodReturnType(m), out);
                    for (Parameter p : m.getParameters())
                        if (p.isAnnotationPresent(RequestBody.class)) collect(ResolvableType.forType(p.getParameterizedType()), in);
                }
            }
            out.removeAll(in);
            Map<String, Schema> schemas = api.getComponents().getSchemas();
            // springdoc leaves out the fields of a @JsonUnwrapped component; add them so the description matches the JSON
            for (Class<?> c : out)
                for (RecordComponent rc : c.getRecordComponents()) {
                    Schema<?> schema = schemas.get(c.getSimpleName()), inner = schemas.get(rc.getType().getSimpleName());
                    if (schema == null || inner == null || inner.getProperties() == null || !unwrapped(rc)) continue;
                    inner.getProperties().forEach((name, prop) -> schema.addProperty(name, prop));
                }
            for (Class<?> c : out) {
                Schema<?> schema = schemas.get(c.getSimpleName());
                if (schema == null || schema.getProperties() == null) continue;
                List<String> names = new ArrayList<>(schema.getProperties().keySet());
                Collections.sort(names);
                schema.setRequired(names);
                markNullable(c, schema.getProperties());
            }
        };
    }

    /** The annotation is not allowed on a record component itself, so Java puts it on the accessor. */
    private static boolean unwrapped(RecordComponent rc) { return rc.getAccessor().isAnnotationPresent(JsonUnwrapped.class); }

    private static void collect(ResolvableType t, Set<Class<?>> into) {
        Class<?> c = t.resolve();
        if (c == null) return;
        if (c.isSealed()) {
            for (Class<?> sub : c.getPermittedSubclasses()) collect(ResolvableType.forClass(sub), into);
            return;
        }
        if (c.isRecord()) {
            if (!into.add(c)) return;
            for (RecordComponent rc : c.getRecordComponents()) collect(ResolvableType.forType(rc.getGenericType()), into);
            return;
        }
        for (ResolvableType g : t.getGenerics()) collect(g, into);
    }

    private static void markNullable(Class<?> record, Map<String, Schema> props) {
        for (RecordComponent rc : record.getRecordComponents()) {
            if (unwrapped(rc) && rc.getType().isRecord()) { markNullable(rc.getType(), props); continue; }
            Class<?> t = rc.getType();
            boolean boxed = Number.class.isAssignableFrom(t) || t == Boolean.class;
            Schema<?> p = props.get(rc.getName());
            if (p != null && (boxed || rc.isAnnotationPresent(Nullable.class) || rc.getAccessor().isAnnotationPresent(Nullable.class))) p.setNullable(true);
        }
    }
}
