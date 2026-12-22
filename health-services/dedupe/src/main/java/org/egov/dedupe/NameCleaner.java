package org.egov.dedupe;

import java.text.Normalizer;
import java.util.Locale;

/** Makes the two forms of a name that dedupe stores. The phone app has the same rule. */
final class NameCleaner {
    private static final String FROM = "ɗɓƙƴŋøłđæœß";
    private static final String[] TO = {"d", "b", "k", "y", "n", "o", "l", "d", "ae", "oe", "ss"};

    private NameCleaner() {
    }

    /** Lower case, no marks, no punctuation, single spaces. */
    static String clean(String name) {
        if (name == null) {
            return "";
        }
        String plain = Normalizer.normalize(name.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        StringBuilder out = new StringBuilder(plain.length());
        for (char c : plain.toCharArray()) {
            int special = FROM.indexOf(c);
            if (special >= 0) {
                out.append(TO[special]);
            } else if (Character.isLetterOrDigit(c)) {
                out.append(c);
            } else if ("'’‘ʼʹ`".indexOf(c) < 0) {
                out.append(' ');
            }
        }
        return out.toString().trim().replaceAll("\\s+", " ");
    }

    /** The cleaned name with each double letter as one letter. The SQL function name_score compares keys. */
    static String key(String name) {
        return clean(name).replaceAll("(\\p{L})\\1+", "$1");
    }
}
