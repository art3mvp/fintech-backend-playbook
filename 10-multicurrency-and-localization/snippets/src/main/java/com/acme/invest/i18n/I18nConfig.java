package com.acme.invest.i18n;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

import java.util.List;
import java.util.Locale;

/**
 * Locale resolution for order-service's REST API.
 *
 * <p>The MessageSource itself is auto-configured by Spring Boot from {@code spring.messages.*}
 * (see application.yaml). We only decide HOW the request locale is chosen:
 * <ul>
 *   <li>Accept-Language header, matched against the languages we actually ship translations for.</li>
 *   <li>Anything else falls back to English, never to the server's JVM default locale
 *       (a container in eu-west-1 might run with en_US or with POSIX "C"; the response must not depend on it).</li>
 * </ul>
 * A logged-in user's saved language preference should win over the header; that is done in the
 * client (it sends Accept-Language from the profile) or with a custom LocaleResolver reading the JWT claim.
 */
@Configuration(proxyBeanMethods = false)
public class I18nConfig {

    @Bean
    public LocaleResolver localeResolver() {
        AcceptHeaderLocaleResolver resolver = new AcceptHeaderLocaleResolver();
        resolver.setSupportedLocales(List.of(Locale.ENGLISH, Locale.GERMAN, Locale.forLanguageTag("es"),
                Locale.FRENCH, Locale.forLanguageTag("nl")));
        resolver.setDefaultLocale(Locale.ENGLISH);
        return resolver;
    }
}
