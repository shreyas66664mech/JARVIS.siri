package com.shreyas.jarvis;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** VOICE_V2: was this sentence written down by the recognizer of the wrong language? Looked at on the phone, in no time. */
final class Lang {
    static final Set<String> EN = new HashSet<>(Arrays.asList(("a an the is are was were am be been do does did have has had will would can could should shall may i you he she it we they me my your his her our their this that these those what when where who why how which and or but if in on at to from of for with about by up down off out over "
            + "not no yes please hey ok okay open close turn set stop start play pause call message send tell ask say show read find search give make take get go come put need want know think like good morning night today tomorrow yesterday now time day alarm timer volume light screen phone laptop camera music song video voice male female "
            + "whatsapp youtube instagram google weather news joke story home college class work bus one two three four five six seven eight nine ten minutes hour there here some any all more next back again").split(" ")));
    static final String KN = "nange|nanage|nanu|naanu|nanna|nimma|ninna|ninu|neenu|nivu|neevu|beku|beku|beda|maadu|madu|maadi|madi|helu|heli|hogu|hogona|hogbeku|banni|oota|uta|yenu|enu|yenadru|yaake|yake|hege|hegidiya|hegiddiya|illa|alla|aytu|ayta|aita|gottu|gotthu|swalpa|tumba|tunba|thumba|ivattu|ivathu|naale|bega|eshtu|yelli|elli|yaru|yavaga|amma?ge|ammange|ammangai|kano|kodu|hudku|hudko|hudku|nodu|kelu"
            + "|\\w{2,}(idini|iddini|ideeni|tini|teeni|theeni|tiya|beku|agide|wagide|aagide|ange)";
    /** English words as the Kannada recognizer writes them */
    static final Set<String> EN_KN = new HashSet<>(Arrays.asList(("ದ ದಿ ಇಸ್ ಈಸ್ ಆರ್ ವಾಟ್ ವಾಟ್ಸ್ ವೈ ಹೌ ಹೂ ವೇರ್ ವೆನ್ ಟರ್ನ್ ಆನ್ ಆಫ್ ಇನ್ ಅಟ್ ಟು ಆಫ್ ಫಾರ್ ವಿತ್ ಅಬೌಟ್ ಐ ಯು ಮೈ ಯುವರ್ ಮಿ ಮೀ ಇಟ್ ದಿಸ್ ದಟ್ ಎ ಅ ಆ ಆನ್ಸರ್ ಅಂಡ್ ಆಂಡ್ ಆರ್ ಪ್ಲೀಸ್ ಓಪನ್ ಕ್ಲೋಸ್ ಸೆಟ್ ಸ್ಟಾಪ್ ಸ್ಟಾರ್ಟ್ ಪ್ಲೇ "
            + "ಸೆಂಡ್ ಟೆಲ್ ಆಸ್ಕ್ ಸೇ ಶೋ ಗಿವ್ ಮೇಕ್ ಗೋ ಕಮ್ ಬ್ಯಾಕ್ ಟುಡೇ ಟುಮಾರೋ ನೌ ಟೈಮ್ ಲೈಕ್ ವಾಯ್ಸ್ ಮೇಲ್ ಫಿಮೇಲ್ ಫೀಮೇಲ್ ಜೋಕ್ ಶಾರ್ಟ್ ಹೇ ಕ್ಯಾನ್ ಡು ಡಸ್ ವಿಲ್ ನಾಟ್ ನೋ ಯೆಸ್ ಗುಡ್ ಮಾರ್ನಿಂಗ್ ನೈಟ್ ಐಯಮ್ ಐಮ್ ವಾಂಟ್ ನೀಡ್").split(" ")));

    static String[] words(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N} ]+", " ").trim().split("\\s+"); }

    /** a name in Kannada letters, in English letters: contacts and apps are saved that way */
    static String latin(String s) {
        if (!GemVoice.kn(s)) return s;
        String t = s.replace("ಅಮ್ಮಂಗೆ", "ಅಮ್ಮ").replace("ಅಪ್ಪಂಗೆ", "ಅಪ್ಪ").replaceAll("(ನಿಗೆ|ಗೆ|ನಿಂದ)(?= |$)", "").trim();
        try { t = android.icu.text.Transliterator.getInstance("Kannada-Latin; Latin-ASCII").transliterate(t); } catch (Throwable e) { return s; }
        return t.replaceAll("[^A-Za-z0-9 ]", "").trim();
    }

    static double english(String s) {
        String[] w = words(s);
        int n = 0;
        for (String x : w) if (EN.contains(x)) n++;
        return (double) n / w.length;
    }

    /** true = this was really Kannada, false = really English, null = fits, or not sure */
    static Boolean other(String s) {
        String[] w = words(s);
        int n = 0;
        if (GemVoice.kn(s)) {
            for (String x : w) if (EN_KN.contains(x)) n++;
            return n * 5 >= w.length * 2 ? Boolean.FALSE : null;          // four of ten
        }
        for (String x : w) if (x.matches(KN)) n++;
        return n > 0 && english(s) < 0.3 && (n > 1 || w.length < 6) ? Boolean.TRUE : null;
    }
}
