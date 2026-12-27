package com.smartats.core_service.config;

import com.smartats.core_service.security.AuthCookies;
import com.smartats.core_service.security.CsrfHeaderFilter;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The API description served at /api/openapi and shown as a page at /api/docs.
 * It is generated from the controllers on every start, so it cannot drift from the code.
 */
@Configuration
public class OpenApiConfig {

    static final String COOKIE_AUTH = "loginCookie";

    @Bean
    public OpenAPI smartAtsOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Smart ATS API")
                        .version("1.0")
                        .description("""
                                REST API of the Smart ATS core service.

                                **Logging in:** call `POST /api/auth/login`. The response sets an HttpOnly cookie \
                                (`%s` for recruiters, `%s` for candidates) that the browser sends with every later \
                                request, including the ones made from this page. The two websites add `%s: recruiter` \
                                or `%s: candidate` so each uses its own cookie; without it the recruiter cookie is tried first.

                                **Changes need a header:** every POST and PATCH must carry `%s` (any value). \
                                It is already filled in on this page.

                                **Errors** come back as `{"error": "..."}` with the HTTP status: 400 bad input, \
                                401 not logged in, 403 wrong role, 404 not found or not yours, 429 too many \
                                attempts, 503 busy or a dependency is down.""".formatted(
                                AuthCookies.RECRUITER, AuthCookies.CANDIDATE, AuthCookies.APP_HEADER,
                                AuthCookies.APP_HEADER, CsrfHeaderFilter.HEADER)))
                .components(new Components().addSecuritySchemes(COOKIE_AUTH, new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.COOKIE)
                        .name(AuthCookies.RECRUITER)
                        .description("Set by POST /api/auth/login.")))
                .addSecurityItem(new SecurityRequirement().addList(COOKIE_AUTH));
    }

    /** Adds the anti-CSRF header to every operation that changes something. */
    @Bean
    public OpenApiCustomizer csrfHeaderOnChanges() {
        return openApi -> openApi.getPaths().values().forEach(path ->
                path.readOperationsMap().forEach((method, operation) -> {
                    if (method != PathItem.HttpMethod.GET && method != PathItem.HttpMethod.HEAD
                            && method != PathItem.HttpMethod.OPTIONS) {
                        operation.addParametersItem(new HeaderParameter()
                                .name(CsrfHeaderFilter.HEADER)
                                .required(true)
                                .description("Blocks cross-site form posts. Any value works.")
                                .schema(new StringSchema()._default("XMLHttpRequest")));
                    }
                }));
    }
}
