package com.acme.invest.i18n;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cheap CI guard for translations, run for every shipped language:
 * same key set as the default bundle, same placeholders, valid MessageFormat syntax, and every
 * ApiErrorCode has a title and a detail. Catches the classic "new error code, forgot the German file".
 */
class MessageBundlesTest {

    static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)");

    @ParameterizedTest(name = "messages_{0}.properties is complete")
    @ValueSource(strings = {"de", "es", "fr"})
    void translationHasSameKeysAndPlaceholdersAsDefault(String lang) throws IOException {
        Properties base = load("i18n/messages.properties");
        Properties translated = load("i18n/messages_" + lang + ".properties");

        assertEquals(new TreeSet<>(base.stringPropertyNames()), new TreeSet<>(translated.stringPropertyNames()),
                "key set differs for " + lang);
        for (String key : base.stringPropertyNames()) {
            assertEquals(placeholders(base.getProperty(key)), placeholders(translated.getProperty(key)),
                    "placeholders differ for " + key + " in " + lang);
            new MessageFormat(translated.getProperty(key), Locale.forLanguageTag(lang)); // throws on bad syntax
        }
    }

    @ParameterizedTest(name = "every ApiErrorCode has messages ({0})")
    @ValueSource(strings = {"", "_de", "_es", "_fr"})
    void everyErrorCodeIsTranslated(String suffix) throws IOException {
        Properties props = load("i18n/messages" + suffix + ".properties");
        for (ApiErrorCode code : ApiErrorCode.values()) {
            assertTrue(props.containsKey(code.titleKey()), code.titleKey() + " missing" + suffix);
            assertTrue(props.containsKey(code.detailKey()), code.detailKey() + " missing" + suffix);
        }
    }

    @ParameterizedTest(name = "single quotes are doubled in {0}")
    @ValueSource(strings = {"", "_de", "_es", "_fr"})
    void apostrophesSurviveMessageFormat(String suffix) throws IOException {
        Properties props = load("i18n/messages" + suffix + ".properties");
        for (String key : props.stringPropertyNames()) {
            String rendered = new MessageFormat(props.getProperty(key), Locale.ROOT).format(new Object[]{"A", "B"});
            // A lone ' swallows the following text up to the next ', so placeholders silently vanish.
            assertFalse(rendered.contains("{"), key + " renders a raw placeholder: " + rendered);
        }
    }

    static Set<String> placeholders(String pattern) {
        Matcher m = PLACEHOLDER.matcher(pattern);
        Set<String> found = new TreeSet<>();
        while (m.find()) found.add(m.group(1));
        return found;
    }

    static Properties load(String resource) throws IOException {
        try (InputStream in = MessageBundlesTest.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) throw new IOException("missing " + resource);
            Properties p = new Properties();
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8)); // explicit UTF-8: Properties.load(InputStream) is ISO-8859-1
            return p;
        }
    }
}
