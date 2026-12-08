package com.acme.invest.i18n;

import com.acme.invest.money.Money;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.URI;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;

/**
 * Produces RFC 9457 problem details whose title/detail are resolved through MessageSource for the
 * request locale. Extending ResponseEntityExceptionHandler also gives localized messages for Spring MVC's
 * own exceptions: Spring looks up "problemDetail.title.<exception FQCN>" / "problemDetail.<exception FQCN>"
 * in the same MessageSource (see messages*.properties).
 *
 * <p>Example response for Accept-Language: de
 * <pre>{@code
 * HTTP/1.1 422
 * Content-Type: application/problem+json
 * {
 *   "type": "https://api.acme-invest.example/problems/insufficient-funds",
 *   "title": "Unzureichendes Guthaben",
 *   "status": 422,
 *   "detail": "Für diese Order werden 1.250,00 € benötigt, verfügbar sind 980,10 €.",
 *   "code": "INSUFFICIENT_FUNDS",
 *   "args": { "required": {"amount":"1250.00","currency":"EUR"}, "available": {"amount":"980.10","currency":"EUR"} }
 * }
 * }</pre>
 */
@RestControllerAdvice
public class LocalizedProblemHandler extends ResponseEntityExceptionHandler {

    private final MessageSource messages;

    public LocalizedProblemHandler(MessageSource messages) {
        this.messages = messages;
        // The base class is MessageSourceAware: Spring injects the same MessageSource into it, which is what
        // localizes Spring MVC's own exceptions (validation errors, 405, 415...).
    }

    @ExceptionHandler(DomainException.class)
    public ProblemDetail handle(DomainException ex) {
        Locale locale = LocaleContextHolder.getLocale(); // set by the LocaleResolver for this request
        Object[] formattedArgs = ex.args().values().stream()
                .map(arg -> format(arg, locale))
                .toArray();

        ProblemDetail pd = ProblemDetail.forStatus(ex.code().status());
        pd.setType(URI.create("https://api.acme-invest.example/problems/"
                + ex.code().name().toLowerCase(Locale.ROOT).replace('_', '-'))); // Locale.ROOT: no Turkish-i surprises
        pd.setTitle(messages.getMessage(ex.code().titleKey(), null, ex.code().name(), locale));
        pd.setDetail(messages.getMessage(ex.code().detailKey(), formattedArgs, ex.code().name(), locale));
        pd.setProperty("code", ex.code().name());
        pd.setProperty("args", ex.args()); // raw, machine-readable (Money serialised by MoneyJsonComponent)
        return pd;
    }

    /**
     * java.text.MessageFormat formats Number and java.util.Date itself, but knows nothing about Money or
     * java.time, so those are pre-formatted for the locale here. Everything else is passed through.
     */
    private static Object format(Object arg, Locale locale) {
        return switch (arg) {
            case Money m -> MoneyFormatter.format(m, locale);
            case LocalDate d -> d.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale));
            default -> arg;
        };
    }
}
