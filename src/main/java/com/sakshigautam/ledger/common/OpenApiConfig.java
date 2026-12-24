package com.sakshigautam.ledger.common;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The interactive API docs at /swagger-ui. */
@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

    private static final String PROBLEM = "Problem";

    @Bean
    OpenAPI apiDescription() {
        return new OpenAPI().info(new Info()
                .title("Payments Ledger Service")
                .version("v1")
                .description("Moves money between accounts with double-entry bookkeeping. "
                        + "All amounts are whole paise: 100 paise = ₹1. "
                        + "Click Authorize and enter your API key first."))
                .components(new Components().addSecuritySchemes("API key", new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER).name("X-API-Key")))
                .addSecurityItem(new SecurityRequirement().addList("API key"));
    }

    /** The error format is the same everywhere, so it is described once. */
    @Bean
    OpenApiCustomizer problemSchema() {
        Schema<?> field = new ObjectSchema()
                .addProperty("field", new StringSchema())
                .addProperty("message", new StringSchema());
        Schema<?> problem = new ObjectSchema()
                .description("Problem details (RFC 9457)")
                .addProperty("title", new StringSchema())
                .addProperty("status", new IntegerSchema())
                .addProperty("detail", new StringSchema())
                .addProperty("code", new StringSchema()._enum(Arrays.stream(ErrorCode.values()).map(Enum::name).toList()))
                .addProperty("errors", new ArraySchema().items(field).description("Only for invalid fields"));
        return api -> api.getComponents().addSchemas(PROBLEM, problem);
    }

    /** Adds each endpoint's {@link FailsWith} codes, grouped by HTTP status, and the rate limit they all share. */
    @Bean
    OperationCustomizer documentRefusals() {
        return (operation, method) -> {
            FailsWith failsWith = method.getMethodAnnotation(FailsWith.class);
            if (failsWith != null) {
                Map<Integer, String> byStatus = Stream.concat(
                        Arrays.stream(failsWith.value()), Stream.of(ErrorCode.RATE_LIMITED)).collect(Collectors.groupingBy(
                        code -> code.status().value(), TreeMap::new,
                        Collectors.mapping(Enum::name, Collectors.joining(", "))));
                byStatus.forEach((status, codes) -> operation.getResponses().addApiResponse(status.toString(),
                        new ApiResponse().description(codes).content(new Content().addMediaType(
                                "application/problem+json",
                                new MediaType().schema(new Schema<>().$ref("#/components/schemas/" + PROBLEM))))));
            }
            return operation;
        };
    }
}
