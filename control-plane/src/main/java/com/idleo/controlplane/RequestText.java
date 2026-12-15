package com.idleo.controlplane;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.KeyDeserializer;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.deser.jdk.StringDeserializer;
import tools.jackson.databind.module.SimpleModule;

/**
 * The text a request may hold, decided once for every request: no NUL, which PostgreSQL can't store and would answer
 * with a 500, and no half of a UTF-16 surrogate pair, which can't be written as UTF-8 at all and would be stored as
 * {@code ?}. Every string and every map key of a JSON body goes through it, and every query parameter's name and
 * values, so a request holding either is refused before a handler sees it, as a 400 {@code validation-failed} naming
 * the field or parameter, as any other invalid field is (ProblemDetailsAdvice).
 */
@Configuration(proxyBeanMethods = false)
class RequestText implements WebMvcConfigurer {

    /** Whether {@code text} is text the API takes. */
    static boolean readable(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\u0000') {
                return false;
            }
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                    i++;
                    continue;
                }
                return false;
            }
            if (Character.isLowSurrogate(c)) {
                return false;
            }
        }
        return true;
    }

    /** What the refusal says, by which ProblemDetailsAdvice knows it for this one. */
    static final String UNREADABLE = "holds a NUL or half of a surrogate pair";

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new Parameters());
    }

    /** Refuses a request whose query parameters hold text the API doesn't take, naming the first such parameter. */
    static final class Parameters implements HandlerInterceptor {

        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            for (Map.Entry<String, String[]> parameter :
                    request.getParameterMap().entrySet()) {
                var name = parameter.getKey();
                if (!readable(name)) {
                    throw ApiProblem.invalid("query", "can't hold a NUL character or half of a surrogate pair.");
                }
                for (var value : parameter.getValue()) {
                    if (value != null && !readable(value)) {
                        throw ApiProblem.invalid(name, "can't hold a NUL character or half of a surrogate pair.");
                    }
                }
            }
            return true;
        }
    }

    @Bean
    JacksonModule readableText() {
        var module = new SimpleModule("request-text");
        module.addDeserializer(String.class, new ValueDeserializer<String>() {
            @Override
            public String deserialize(JsonParser parser, DeserializationContext context) {
                var text = StringDeserializer.instance.deserialize(parser, context);
                if (text != null && !readable(text)) {
                    return (String) context.handleWeirdStringValue(String.class, text, UNREADABLE);
                }
                return text;
            }
        });
        module.addKeyDeserializer(String.class, new KeyDeserializer() {
            @Override
            public Object deserializeKey(String key, DeserializationContext context) {
                return readable(key) ? key : context.handleWeirdKey(String.class, key, UNREADABLE);
            }
        });
        return module;
    }
}
