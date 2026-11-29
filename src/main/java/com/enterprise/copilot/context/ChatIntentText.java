package com.enterprise.copilot.context;

import java.text.Normalizer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class ChatIntentText {

    private static final Pattern QUOTE = Pattern.compile("“[^”]*”|「[^」]*」|『[^』]*』|\"[^\"]*\"|`[^`]*`");
    private static final Pattern CLAUSE_SEPARATOR = Pattern.compile("[,。;!\\r\\n]+");

    private ChatIntentText() {
    }

    static String normalize(String message) {
        return QUOTE.matcher(Normalizer.normalize(message, Normalizer.Form.NFKC)).replaceAll("…");
    }

    static Stream<String> clauses(String text) {
        return CLAUSE_SEPARATOR.splitAsStream(text).map(String::strip);
    }
}
