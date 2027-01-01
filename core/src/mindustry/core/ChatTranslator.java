package mindustry.core;

import arc.*;
import arc.files.*;
import arc.func.*;
import arc.struct.*;
import arc.util.*;
import arc.util.io.*;
import arc.util.serialization.*;

import java.io.*;
import java.net.*;
import java.nio.charset.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

import static mindustry.Vars.*;

/**
 * Asynchronous chat translator powered by the official MyMemory REST API
 * ({@code https://api.mymemory.translated.net/get}) paired with a lazy-loaded
 * Mindustry Game Term Glossary parsed from the bundled localization files.
 */
public final class ChatTranslator{
    public static final String API_URL = "https://api.mymemory.translated.net/get";
    public static final String GLOSSARY_HIGHLIGHT_COLOR = "[#e8d19c]";
    public static final String SUBLINE_COLOR = "[white]";
    public static final int MAX_QUERY_BYTES = 500;
    private static final int MAX_CACHE_ENTRIES = 250;
    private static final int MAX_AUTO_QUEUE = 12;
    private static final long AUTO_DISPATCH_INTERVAL_MS = 1000L;
    private static final int AUTO_JITTER_MIN_MS = 150;
    private static final int AUTO_JITTER_MAX_MS = 600;
    private static final int MAX_CONCURRENT_HTTP = 2;
    private static final double MANUAL_BUCKET_CAP = 3.0;
    private static final double MANUAL_REFILL_PER_SEC = 1.0;
    private static final int CIRCUIT_BREAKER_THRESHOLD = 3;
    private static final long BACKOFF_BASE_MS = 30_000L;
    private static final long BACKOFF_MAX_MS = 300_000L;
    private static final long MANUAL_LIMIT_RETRY_MS = 15 * 60_000L;
    private static final int ANON_DAILY_CHARS = 5_000;
    private static final int EMAIL_DAILY_CHARS = 50_000;
    private static final double AUTO_BUDGET_FRACTION = 0.90;
    private static final String PREF_LIMIT_UNTIL = "qol.chattranslate.limituntil";
    private static final String PREF_BUDGET_DAY = "qol.chattranslate.day";
    private static final String PREF_BUDGET_CHARS = "qol.chattranslate.chars";
    private static final long OWN_MESSAGE_TTL_MS = 15_000L;
    private static final int MAX_OWN_MESSAGES = 8;
    private static final String PLACEHOLDER_PREFIX = "MNDTR";

    private static final Pattern PRIVATE_USE_PATTERN = Pattern.compile("[\\uE000-\\uF8FF]");
    private static final Pattern BRACKET_TAG_PATTERN = Pattern.compile(
        "\\[(?i:#[0-9a-f]{3,8}|accent|stat|negstat|highlight|royal|gold|red|green|blue|white|black|gray|lightgray|darkgray|"
        + "slate|sky|cyan|teal|lime|olive|yellow|orange|coral|scarlet|crimson|pink|magenta|purple|violet|navy|clear|"
        + "brown|tan|salmon|brick|forest|goldenrod|acid|maroon|chartreuse|fire|lavender|light_gray|dark_gray)?]"
    );
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("(?i)MNDTR(\\d+)");
    private static final Pattern GLOSSARY_KEY_PATTERN = Pattern.compile("^(unit|block|item|liquid|status|planet)\\.[a-z0-9_-]+\\.name$");
    private static final Pattern HTML_NUMERIC_DEC = Pattern.compile("&#(\\d+);");
    private static final Pattern HTML_NUMERIC_HEX = Pattern.compile("&#[xX]([0-9a-fA-F]+);");
    private static final Pattern NON_LATIN_DIACRITIC = Pattern.compile("[^\\x00-\\x7F]");

    private static final ObjectSet<String> TRIVIAL_WORDS = ObjectSet.with(
        "gg", "ok", "ty", "thx", "np", "gl", "hf", "ez", "lol", "xd", "brb", "afk", "jk", "omg", "wtf", "idk", "yes", "no", "yo", "hi", "hey", "bye", "wb", "rip", "f", "w", "l"
    );

    private static final ObjectSet<String> ENGLISH_HINTS = ObjectSet.with(
        "the", "is", "are", "was", "were", "to", "of", "in", "for", "on", "with", "at", "by", "from", "and", "or", "but",
        "need", "help", "build", "core", "power", "more", "please", "pls", "plz", "thanks", "thank", "wait", "stop", "go",
        "attack", "defend", "where", "what", "why", "how", "who", "when", "can", "you", "we", "i", "my", "our", "your",
        "this", "that", "here", "there", "not", "dont", "don't", "have", "has", "make", "get", "put", "place", "fix",
        "broken", "low", "full", "empty", "wave", "enemy", "boss", "units", "unit", "router", "cryo", "thorium",
        "silicon", "titanium", "graphite", "copper", "lead", "sand", "coal", "water", "oil", "phase", "surge", "plast",
        "blast", "reactor", "turret", "wall", "drill", "pump", "conveyor", "bridge", "schematic", "schem", "me", "it",
        "be", "do", "will", "would", "could", "should", "just", "all", "one", "up", "out", "about", "into", "over", "after"
    );

    /**
     * Truly generic everyday English/Latin words (terrain, status adjectives, or ambiguous nouns like "wave")
     * that frequently appear in ordinary non-game chat and are skipped completely.
     */
    private static final ObjectSet<String> AMBIGUOUS_HOMOGRAPHS = ObjectSet.with(
        "wave", "space", "empty", "message", "switch", "door", "sun", "dynamic",
        "water", "ice", "snow", "sand", "stone", "dirt", "grass", "moss", "mud", "tar", "salt", "pine",
        "cliff", "shale", "boulder", "pebbles", "tendrils", "shrubs", "craters",
        "wet", "slow", "fast", "burning", "freezing", "melting", "shocked", "blasted", "muddy",
        "corroded", "electrified", "unmoving", "disarmed", "shielded", "invincible", "tarred", "sapped"
    );

    /**
     * Uniquely Mindustry single-word terms that are always safe for direct Tier-1 inline replacement
     * (alongside all multi-word and CJK terms). Every other single-word alphabetic game term automatically
     * uses Tier-2 hybrid glossing so grammar and ordinary meanings never break, including for modded content.
     */
    private static final ObjectSet<String> DIRECT_SINGLE_WORD_TERMS = ObjectSet.with(
        "cryofluid", "plastanium", "metaglass", "pyratite", "thorium", "beryllium", "tungsten", "carbide",
        "neoplasm", "arkycite", "toxopid", "foreshadow", "serpulo", "erekir", "conveyor", "unloader"
    );

    private static final String[] LATIN_FOREIGN_GLOSSARY_CODES = {"es", "pt", "fr", "de", "pl", "tr", "vi", "id", "it"};

    public static final LanguageOption[] LANGUAGES = {
        new LanguageOption("en", "English", ""),
        new LanguageOption("zh-CN", "简体中文", "zh_CN"),
        new LanguageOption("zh-TW", "正體中文", "zh_TW"),
        new LanguageOption("ru", "Русский", "ru"),
        new LanguageOption("uk", "Українська", "uk_UA"),
        new LanguageOption("ja", "日本語", "ja"),
        new LanguageOption("ko", "한국어", "ko"),
        new LanguageOption("es", "Español", "es"),
        new LanguageOption("pt", "Português", "pt_BR"),
        new LanguageOption("fr", "Français", "fr"),
        new LanguageOption("de", "Deutsch", "de"),
        new LanguageOption("it", "Italiano", "it"),
        new LanguageOption("pl", "Polski", "pl"),
        new LanguageOption("tr", "Türkçe", "tr"),
        new LanguageOption("vi", "Tiếng Việt", "vi"),
        new LanguageOption("id", "Bahasa Indonesia", "id_ID"),
        new LanguageOption("th", "ไทย", "th"),
        new LanguageOption("ar", "العربية", null),
        new LanguageOption("nl", "Nederlands", "nl"),
        new LanguageOption("cs", "Čeština", "cs"),
        new LanguageOption("hu", "Magyar", "hu"),
        new LanguageOption("ro", "Română", "ro"),
        new LanguageOption("sv", "Svenska", "sv"),
        new LanguageOption("fi", "Suomi", "fi"),
        new LanguageOption("da", "Dansk", "da"),
        new LanguageOption("bg", "Български", "bg"),
        new LanguageOption("be", "Беларуская", "be"),
        new LanguageOption("sr", "Српски", "sr"),
        new LanguageOption("fil", "Filipino", "fil"),
        new LanguageOption("ca", "Català", "ca"),
        new LanguageOption("et", "Eesti", "et"),
        new LanguageOption("eu", "Euskara", "eu"),
        new LanguageOption("lt", "Lietuvių", "lt"),
        new LanguageOption("tk", "Türkmen dili", "tk"),
        new LanguageOption("el", "Ελληνικά", null),
        new LanguageOption("hi", "हिन्दी", null)
    };

    private static final ObjectMap<String, LanguageOption> LANG_BY_CODE = new ObjectMap<>();
    private static final ObjectMap<String, String> LANG_ALIASES = new ObjectMap<>();

    static{
        for(LanguageOption opt : LANGUAGES){
            LANG_BY_CODE.put(opt.code, opt);
            LANG_ALIASES.put(opt.code.toLowerCase(Locale.ROOT), opt.code);
            LANG_ALIASES.put(opt.code.toLowerCase(Locale.ROOT).replace('-', '_'), opt.code);
            if(opt.bundleSuffix != null && !opt.bundleSuffix.isEmpty()){
                LANG_ALIASES.put(opt.bundleSuffix.toLowerCase(Locale.ROOT), opt.code);
                LANG_ALIASES.put(opt.bundleSuffix.toLowerCase(Locale.ROOT).replace('_', '-'), opt.code);
            }
        }
        LANG_ALIASES.put("zh", "zh-CN");
        LANG_ALIASES.put("cn", "zh-CN");
        LANG_ALIASES.put("chs", "zh-CN");
        LANG_ALIASES.put("hans", "zh-CN");
        LANG_ALIASES.put("tw", "zh-TW");
        LANG_ALIASES.put("cht", "zh-TW");
        LANG_ALIASES.put("hant", "zh-TW");
        LANG_ALIASES.put("hk", "zh-TW");
        LANG_ALIASES.put("jp", "ja");
        LANG_ALIASES.put("jpn", "ja");
        LANG_ALIASES.put("kr", "ko");
        LANG_ALIASES.put("kor", "ko");
        LANG_ALIASES.put("ua", "uk");
        LANG_ALIASES.put("ukr", "uk");
        LANG_ALIASES.put("br", "pt");
        LANG_ALIASES.put("pt_pt", "pt");
        LANG_ALIASES.put("pt-pt", "pt");
        LANG_ALIASES.put("in_id", "id");
        LANG_ALIASES.put("in-id", "id");
        LANG_ALIASES.put("nl_be", "nl");
        LANG_ALIASES.put("nl-be", "nl");
        LANG_ALIASES.put("eng", "en");
        LANG_ALIASES.put("rus", "ru");
        LANG_ALIASES.put("esp", "es");
        LANG_ALIASES.put("spa", "es");
        LANG_ALIASES.put("ger", "de");
        LANG_ALIASES.put("deu", "de");
        LANG_ALIASES.put("fra", "fr");
        LANG_ALIASES.put("fre", "fr");
        LANG_ALIASES.put("ita", "it");
        LANG_ALIASES.put("pol", "pl");
        LANG_ALIASES.put("tur", "tr");
        LANG_ALIASES.put("vie", "vi");
        LANG_ALIASES.put("ind", "id");
        LANG_ALIASES.put("tha", "th");
        LANG_ALIASES.put("ara", "ar");
        LANG_ALIASES.put("gre", "el");
        LANG_ALIASES.put("ell", "el");
        LANG_ALIASES.put("hin", "hi");
    }

    private static final Object LOCK = new Object();
    private static final LinkedHashMap<String, TranslationRecord> CACHE = new LinkedHashMap<>(64, 0.75f, true){
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, TranslationRecord> eldest){
            return size() > MAX_CACHE_ENTRIES;
        }
    };
    private static final ObjectMap<String, Seq<Cons<TranslationResult>>> IN_FLIGHT = new ObjectMap<>();
    private static final Deque<AutoJob> AUTO_QUEUE = new ArrayDeque<>();
    private static long lastAutoDispatchMs = 0L;
    private static boolean autoDrainScheduled = false;
    private static int activeHttpRequests = 0;
    private static double manualTokens = MANUAL_BUCKET_CAP;
    private static long lastManualRefillMs = System.currentTimeMillis();
    private static int consecutiveNetworkErrors = 0;
    private static volatile long backoffUntilMs = 0L;
    private static volatile long dailyLimitUntilMs = 0L;
    private static volatile long dailyLimitTimeMs = 0L;
    private static boolean limitLoadedFromSettings = false;
    private static String budgetDayUtc = "";
    private static int budgetCharsUsed = 0;
    private static boolean budgetLoadedFromSettings = false;

    private static final Seq<OwnMessage> RECENT_OWN_MESSAGES = new Seq<>(MAX_OWN_MESSAGES);

    private ChatTranslator(){
    }

    // ---- Language helpers ----

    public static @Nullable String normalizeLangCode(@Nullable String raw){
        if(raw == null) return null;
        String key = raw.trim().toLowerCase(Locale.ROOT);
        if(key.isEmpty()) return null;
        String mapped = LANG_ALIASES.get(key);
        if(mapped != null) return mapped;
        int dash = key.indexOf('-');
        int under = key.indexOf('_');
        int sep = dash >= 0 ? (under >= 0 ? Math.min(dash, under) : dash) : under;
        if(sep > 0){
            return LANG_ALIASES.get(key.substring(0, sep));
        }
        return null;
    }

    public static String resolveTargetLanguage(){
        String configured = ForkQoL.chatTranslateTarget;
        if(configured != null && !configured.isEmpty() && !"auto".equalsIgnoreCase(configured)){
            String norm = normalizeLangCode(configured);
            if(norm != null) return norm;
        }
        String localeStr = null;
        if(Core.bundle != null && Core.bundle.getLocale() != null){
            localeStr = Core.bundle.getLocale().toString();
        }
        if(localeStr == null || localeStr.isEmpty()){
            localeStr = Locale.getDefault().toString();
        }
        String norm = normalizeLangCode(localeStr);
        return norm != null ? norm : "en";
    }

    public static String getLanguageDisplayName(@Nullable String code){
        if(code == null || code.isEmpty()) return "Unknown";
        if("auto".equalsIgnoreCase(code)){
            String resolved = resolveTargetLanguage();
            return "Auto (" + getLanguageDisplayName(resolved) + ")";
        }
        LanguageOption opt = LANG_BY_CODE.get(code);
        return opt != null ? opt.displayName : code;
    }

    public static String getTargetDisplayLabel(){
        String configured = ForkQoL.chatTranslateTarget;
        if(configured == null || configured.isEmpty() || "auto".equalsIgnoreCase(configured)){
            return "Auto (" + getLanguageDisplayName(resolveTargetLanguage()) + ")";
        }
        String norm = normalizeLangCode(configured);
        if(norm == null) return configured;
        return getLanguageDisplayName(norm) + " (" + norm + ")";
    }

    // ---- Message parsing & filtering ----

    public static String stripFormatting(@Nullable String raw){
        if(raw == null || raw.isEmpty()) return "";
        String s = Strings.stripColors(raw);
        // Strip leftover bracket color/style markers like [#fff] or []
        s = BRACKET_TAG_PATTERN.matcher(s).replaceAll("");
        s = PRIVATE_USE_PATTERN.matcher(s).replaceAll("");
        s = WHITESPACE_PATTERN.matcher(s).replaceAll(" ").trim();
        return s;
    }

    public static ParsedMessage parseIncomingMessage(@Nullable String raw){
        String stripped = stripFormatting(raw);
        if(stripped.isEmpty()){
            return new ParsedMessage(false, "", "");
        }

        // Vanilla NetServer.chatFormatter renders "[PlayerName]: message" (colors already stripped;
        // Arc's Strings.stripColors preserves escaped "[[" prefixes, so unwrap nested brackets).
        if(stripped.startsWith("[")){
            int close = stripped.indexOf("]: ");
            if(close > 1 && close + 3 < stripped.length()){
                String sender = stripped.substring(1, close).trim();
                while(sender.startsWith("[") && sender.endsWith("]") && sender.length() > 2){
                    sender = sender.substring(1, sender.length() - 1).trim();
                }
                while(sender.startsWith("[") && sender.length() > 1){
                    sender = sender.substring(1).trim();
                }
                String body = stripped.substring(close + 3).trim();
                if(!sender.isEmpty() && !body.isEmpty()){
                    return new ParsedMessage(true, sender, body);
                }
            }
        }
        // Common server format "<PlayerName>: message"
        if(stripped.startsWith("<")){
            int close = stripped.indexOf(">: ");
            if(close > 1 && close + 3 < stripped.length()){
                String sender = stripped.substring(1, close).trim();
                String body = stripped.substring(close + 3).trim();
                if(!sender.isEmpty() && !body.isEmpty()){
                    return new ParsedMessage(true, sender, body);
                }
            }
        }
        // Custom MP server formats: "Name » message" or "[Rank] Name: message" / "Name: message"
        int guillemet = stripped.indexOf(" » ");
        if(guillemet > 0 && guillemet <= 48 && guillemet + 3 < stripped.length()){
            String sender = stripped.substring(0, guillemet).trim();
            String body = stripped.substring(guillemet + 3).trim();
            if(!sender.isEmpty() && !body.isEmpty()){
                return new ParsedMessage(true, sender, body);
            }
        }
        int colon = stripped.indexOf(": ");
        if(colon > 0 && colon <= 40 && colon + 2 < stripped.length()){
            String sender = stripped.substring(0, colon).trim();
            String body = stripped.substring(colon + 2).trim();
            String lowerSender = sender.toLowerCase(Locale.ROOT);
            boolean looksLikeSystem = lowerSender.equals("server") || lowerSender.equals("system")
                || lowerSender.equals("info") || lowerSender.equals("warn") || lowerSender.equals("error")
                || lowerSender.startsWith("http") || sender.contains("//") || sender.matches(".*\\d{1,2}:\\d{2}.*");
            if(!sender.isEmpty() && !body.isEmpty() && !looksLikeSystem && !sender.contains("   ")){
                return new ParsedMessage(true, sender, body);
            }
        }

        return new ParsedMessage(false, "", stripped);
    }

    public static void recordOwnSentMessage(@Nullable String rawBody){
        String clean = stripFormatting(rawBody);
        if(clean.isEmpty()) return;
        long now = System.currentTimeMillis();
        synchronized(RECENT_OWN_MESSAGES){
            pruneOwnMessages(now);
            RECENT_OWN_MESSAGES.add(new OwnMessage(clean, now));
            while(RECENT_OWN_MESSAGES.size > MAX_OWN_MESSAGES){
                RECENT_OWN_MESSAGES.remove(0);
            }
        }
    }

    private static void pruneOwnMessages(long now){
        for(int i = RECENT_OWN_MESSAGES.size - 1; i >= 0; i--){
            if(now - RECENT_OWN_MESSAGES.get(i).timeMs > OWN_MESSAGE_TTL_MS){
                RECENT_OWN_MESSAGES.remove(i);
            }
        }
    }

    public static void clearOwnMessages(){
        synchronized(RECENT_OWN_MESSAGES){
            RECENT_OWN_MESSAGES.clear();
        }
    }

    public static boolean isOwnMessage(@Nullable ParsedMessage parsed){
        if(parsed == null || !parsed.isPlayerMessage) return false;
        if(player != null && player.name != null){
            String myName = stripFormatting(player.name);
            if(!myName.isEmpty() && myName.equals(parsed.sender)){
                return true;
            }
        }
        long now = System.currentTimeMillis();
        synchronized(RECENT_OWN_MESSAGES){
            pruneOwnMessages(now);
            for(int i = 0; i < RECENT_OWN_MESSAGES.size; i++){
                if(RECENT_OWN_MESSAGES.get(i).body.equals(parsed.body)){
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean isTrivialText(@Nullable String body){
        if(body == null) return true;
        String trimmed = body.trim();
        if(trimmed.isEmpty() || trimmed.startsWith("/")) return true;

        String lower = trimmed.toLowerCase(Locale.ROOT);
        if(TRIVIAL_WORDS.contains(lower)) return true;

        int letters = 0;
        int cjkOrKanaOrHangul = 0;
        for(int i = 0; i < trimmed.length(); ){
            int cp = trimmed.codePointAt(i);
            i += Character.charCount(cp);
            if(isHan(cp) || isKana(cp) || isHangul(cp)){
                cjkOrKanaOrHangul++;
                letters++;
            }else if(Character.isLetter(cp)){
                letters++;
            }
        }
        if(cjkOrKanaOrHangul >= 1) return false;
        return letters < 2;
    }

    /**
     * Fast Unicode script detector. Returns a canonical MyMemory language code for
     * non-Latin scripts, or {@code null} for Latin scripts (let MyMemory autodetect).
     */
    public static @Nullable String detectScriptLanguage(@Nullable String text){
        if(text == null || text.isEmpty()) return null;
        int han = 0, kana = 0, hangul = 0, cyrillic = 0, arabic = 0, thai = 0, greek = 0, devanagari = 0, latin = 0;
        int ukrainianHits = 0, belarusianHits = 0, serbianHits = 0;
        for(int i = 0; i < text.length(); ){
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if(isKana(cp)){
                kana++;
            }else if(isHangul(cp)){
                hangul++;
            }else if(isHan(cp)){
                han++;
            }else if(cp >= 0x0400 && cp <= 0x052F){
                cyrillic++;
                int low = Character.toLowerCase(cp);
                if(low == 0x0456 || low == 0x0457 || low == 0x0454 || low == 0x0491) ukrainianHits++; // і ї є ґ
                if(low == 0x045E) belarusianHits++; // ў
                if(low == 0x0452 || low == 0x0458 || low == 0x0459 || low == 0x045A || low == 0x045B || low == 0x045F) serbianHits++; // ђ ј љ њ ћ џ
            }else if((cp >= 0x0600 && cp <= 0x06FF) || (cp >= 0x0750 && cp <= 0x077F)){
                arabic++;
            }else if(cp >= 0x0E00 && cp <= 0x0E7F){
                thai++;
            }else if(cp >= 0x0370 && cp <= 0x03FF){
                greek++;
            }else if(cp >= 0x0900 && cp <= 0x097F){
                devanagari++;
            }else if((cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z') || (cp >= 0x00C0 && cp <= 0x024F)){
                latin++;
            }
        }
        if(kana > 0) return "ja";
        if(hangul > 0) return "ko";
        if(han > 0) return "zh-CN";

        String cyrLang = "ru";
        if(belarusianHits > 0){
            cyrLang = "be";
        }else if(serbianHits > 0){
            cyrLang = "sr";
        }else if(ukrainianHits > 0){
            cyrLang = "uk";
        }

        String best = null;
        int bestCount = 0;
        if(cyrillic > bestCount){ best = cyrLang; bestCount = cyrillic; }
        if(arabic > bestCount){ best = "ar"; bestCount = arabic; }
        if(thai > bestCount){ best = "th"; bestCount = thai; }
        if(greek > bestCount){ best = "el"; bestCount = greek; }
        if(devanagari > bestCount){ best = "hi"; bestCount = devanagari; }

        if(best != null && (bestCount >= 2 || latin == 0)){
            return best;
        }
        return null;
    }

    private static boolean isHan(int cp){
        return (cp >= 0x4E00 && cp <= 0x9FFF)
            || (cp >= 0x3400 && cp <= 0x4DBF)
            || (cp >= 0xF900 && cp <= 0xFAFF);
    }

    private static boolean isKana(int cp){
        return (cp >= 0x3040 && cp <= 0x30FF) || (cp >= 0x31F0 && cp <= 0x31FF);
    }

    private static boolean isHangul(int cp){
        return (cp >= 0xAC00 && cp <= 0xD7AF)
            || (cp >= 0x1100 && cp <= 0x11FF)
            || (cp >= 0x3130 && cp <= 0x318F);
    }

    public static boolean looksLikeEnglish(String text){
        if(text == null || text.isEmpty()) return false;
        if(NON_LATIN_DIACRITIC.matcher(text).find()) return false;
        String[] parts = text.toLowerCase(Locale.ROOT).split("[^a-z']+");
        int wordCount = 0;
        int englishHits = 0;
        for(String p : parts){
            if(p.isEmpty()) continue;
            wordCount++;
            if(ENGLISH_HINTS.contains(p)) englishHits++;
        }
        if(wordCount == 0) return false;
        return englishHits > 0;
    }

    public static boolean shouldAutoTranslate(@Nullable String rawMessage, @Nullable String targetLang){
        if(!ForkQoL.chatAutoTranslate) return false;
        if(isDailyLimitReached() || isAutoBudgetExhausted() || isCircuitOpen()) return false;
        String target = targetLang == null || targetLang.isEmpty() ? resolveTargetLanguage() : targetLang;

        ParsedMessage parsed = parseIncomingMessage(rawMessage);
        if(!parsed.isPlayerMessage) return false;
        if(isOwnMessage(parsed)) return false;
        if(isTrivialText(parsed.body)) return false;

        String src = detectScriptLanguage(parsed.body);
        if(src != null){
            if(src.equals("zh-CN")){
                if(target.startsWith("zh") || ForkQoL.isChatTranslateLangSkipped("zh-CN") || ForkQoL.isChatTranslateLangSkipped("zh-TW")){
                    return false;
                }
            }else if(src.equals(target) || ForkQoL.isChatTranslateLangSkipped(src)){
                return false;
            }
            return true;
        }

        // Latin script: avoid spending quota on plain English when English is target or skipped.
        if((target.equals("en") || ForkQoL.isChatTranslateLangSkipped("en")) && looksLikeEnglish(parsed.body)){
            return false;
        }
        return true;
    }

    // ---- Cache keys & public lookup ----

    public static String cacheKeyForIncoming(@Nullable String rawMessage, @Nullable String targetLang){
        String target = targetLang == null || targetLang.isEmpty() ? resolveTargetLanguage() : targetLang;
        ParsedMessage parsed = parseIncomingMessage(rawMessage);
        return parsed.body + "\0" + target;
    }

    public static @Nullable TranslationRecord getCachedIncoming(@Nullable String rawMessage, @Nullable String targetLang){
        String key = cacheKeyForIncoming(rawMessage, targetLang);
        synchronized(LOCK){
            return CACHE.get(key);
        }
    }

    public static boolean isInFlightIncoming(@Nullable String rawMessage, @Nullable String targetLang){
        String key = cacheKeyForIncoming(rawMessage, targetLang);
        synchronized(LOCK){
            return IN_FLIGHT.containsKey(key);
        }
    }

    private static long nextUtcMidnightMs(long nowMs){
        Instant nextMidnight = Instant.ofEpochMilli(nowMs)
            .atZone(ZoneOffset.UTC)
            .toLocalDate()
            .plusDays(1)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant();
        return Math.max(nowMs + 60 * 60_000L, nextMidnight.toEpochMilli());
    }

    private static void ensureLimitLoaded(){
        if(limitLoadedFromSettings) return;
        limitLoadedFromSettings = true;
        if(Core.settings != null){
            dailyLimitUntilMs = Core.settings.getLong(PREF_LIMIT_UNTIL, 0L);
        }
    }

    public static void recordDailyLimitHit(){
        long now = System.currentTimeMillis();
        long until = nextUtcMidnightMs(now);
        synchronized(LOCK){
            limitLoadedFromSettings = true;
            dailyLimitTimeMs = now;
            dailyLimitUntilMs = until;
            if(Core.settings != null){
                Core.settings.put(PREF_LIMIT_UNTIL, until);
            }
            failQueuedAutoJobsLocked("Daily translation limit reached");
        }
    }

    public static boolean isDailyLimitReached(){
        ensureLimitLoaded();
        return System.currentTimeMillis() < dailyLimitUntilMs;
    }

    public static void resetDailyLimitFlag(){
        synchronized(LOCK){
            limitLoadedFromSettings = true;
            dailyLimitUntilMs = 0L;
            dailyLimitTimeMs = 0L;
            if(Core.settings != null){
                Core.settings.put(PREF_LIMIT_UNTIL, 0L);
            }
        }
    }

    public static void onEmailChanged(){
        resetDailyLimitFlag();
    }

    public static int getDailyBudgetChars(){
        String email = ForkQoL.chatTranslateEmail;
        return (email != null && !email.trim().isEmpty() && email.contains("@")) ? EMAIL_DAILY_CHARS : ANON_DAILY_CHARS;
    }

    private static void ensureBudgetLoadedLocked(){
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        if(!budgetLoadedFromSettings){
            budgetLoadedFromSettings = true;
            if(Core.settings != null){
                budgetDayUtc = Core.settings.getString(PREF_BUDGET_DAY, "");
                budgetCharsUsed = Core.settings.getInt(PREF_BUDGET_CHARS, 0);
            }
        }
        if(!today.equals(budgetDayUtc)){
            budgetDayUtc = today;
            budgetCharsUsed = 0;
            if(Core.settings != null){
                Core.settings.put(PREF_BUDGET_DAY, today);
                Core.settings.put(PREF_BUDGET_CHARS, 0);
            }
        }
    }

    public static int getLocalDailyCharsUsed(){
        synchronized(LOCK){
            ensureBudgetLoadedLocked();
            return budgetCharsUsed;
        }
    }

    public static void recordLocalCharsUsed(int chars){
        if(chars <= 0) return;
        synchronized(LOCK){
            ensureBudgetLoadedLocked();
            budgetCharsUsed += chars;
            if(Core.settings != null){
                Core.settings.put(PREF_BUDGET_DAY, budgetDayUtc);
                Core.settings.put(PREF_BUDGET_CHARS, budgetCharsUsed);
            }
        }
    }

    public static boolean isAutoBudgetExhausted(){
        int limit = (int)(getDailyBudgetChars() * AUTO_BUDGET_FRACTION);
        return getLocalDailyCharsUsed() >= limit;
    }

    public static void recordNetworkOrServerFailure(){
        long now = System.currentTimeMillis();
        synchronized(LOCK){
            consecutiveNetworkErrors++;
            if(consecutiveNetworkErrors >= CIRCUIT_BREAKER_THRESHOLD){
                int shift = Math.min(consecutiveNetworkErrors - CIRCUIT_BREAKER_THRESHOLD, 4);
                long delay = Math.min(BACKOFF_MAX_MS, BACKOFF_BASE_MS << shift);
                long jitter = ThreadLocalRandom.current().nextLong(0L, Math.max(1L, delay / 5L));
                backoffUntilMs = now + delay + jitter;
                failQueuedAutoJobsLocked("Translation service temporarily unavailable");
            }
        }
    }

    public static void resetCircuitBreaker(){
        synchronized(LOCK){
            consecutiveNetworkErrors = 0;
            backoffUntilMs = 0L;
        }
    }

    public static boolean isCircuitOpen(){
        return System.currentTimeMillis() < backoffUntilMs;
    }

    public static long circuitRemainingSeconds(){
        long rem = backoffUntilMs - System.currentTimeMillis();
        return rem <= 0L ? 0L : (rem + 999L) / 1000L;
    }

    public static boolean tryConsumeManualToken(){
        long now = System.currentTimeMillis();
        synchronized(LOCK){
            double elapsedSec = Math.max(0.0, (now - lastManualRefillMs) / 1000.0);
            lastManualRefillMs = now;
            manualTokens = Math.min(MANUAL_BUCKET_CAP, manualTokens + elapsedSec * MANUAL_REFILL_PER_SEC);
            if(manualTokens >= 1.0){
                manualTokens -= 1.0;
                return true;
            }
            return false;
        }
    }

    private static void failQueuedAutoJobsLocked(String reason){
        TranslationRecord errRec = new TranslationRecord(reason, reason, true, false, false);
        while(!AUTO_QUEUE.isEmpty()){
            AutoJob dropped = AUTO_QUEUE.pollFirst();
            if(dropped != null){
                completeInFlight(dropped.cacheKey, errRec);
            }
        }
    }

    public static void resetProtectionStateForTests(){
        synchronized(LOCK){
            CACHE.clear();
            IN_FLIGHT.clear();
            AUTO_QUEUE.clear();
            activeHttpRequests = 0;
            manualTokens = MANUAL_BUCKET_CAP;
            lastManualRefillMs = System.currentTimeMillis();
            consecutiveNetworkErrors = 0;
            backoffUntilMs = 0L;
            dailyLimitUntilMs = 0L;
            dailyLimitTimeMs = 0L;
            limitLoadedFromSettings = true;
            budgetDayUtc = LocalDate.now(ZoneOffset.UTC).toString();
            budgetCharsUsed = 0;
            budgetLoadedFromSettings = true;
            if(Core.settings != null){
                Core.settings.put(PREF_LIMIT_UNTIL, 0L);
                Core.settings.put(PREF_BUDGET_DAY, budgetDayUtc);
                Core.settings.put(PREF_BUDGET_CHARS, 0);
            }
        }
    }

    public static void clearCache(){
        synchronized(LOCK){
            CACHE.clear();
            IN_FLIGHT.clear();
            AUTO_QUEUE.clear();
        }
    }

    // ---- Translation execution ----

    public static void translateIncomingAsync(String rawMessage, String targetLang, boolean auto, @Nullable Cons<TranslationResult> callback){
        ParsedMessage parsed = parseIncomingMessage(rawMessage);
        if(parsed.body.isEmpty()){
            dispatchCallback(callback, TranslationResult.error("Nothing to translate"));
            return;
        }
        String target = normalizeLangCode(targetLang);
        if(target == null) target = resolveTargetLanguage();
        String key = parsed.body + "\0" + target;

        synchronized(LOCK){
            TranslationRecord cached = CACHE.get(key);
            if(cached != null && !cached.error){
                dispatchCallback(callback, TranslationResult.fromRecord(cached));
                return;
            }
            if(cached != null && cached.error && auto){
                return;
            }
        }

        // Offline glossary-only shortcut (0 API quota!)
        String src = detectScriptLanguage(parsed.body);
        GlossaryMaskResult mask = GameGlossary.applyMask(parsed.body, src, target);
        if(mask.fullyCovered && (!mask.replacements.isEmpty() || !mask.glossTerms.isEmpty())){
            String display = GameGlossary.restoreTerms(mask.maskedText, mask.replacements, true);
            String plain = GameGlossary.restoreTerms(mask.maskedText, mask.replacements, false);
            if(display != null && plain != null){
                boolean redundant = plain.trim().equalsIgnoreCase(parsed.body.trim());
                String srcTag = formatShortLangTag(src != null ? src : (!target.equals("en") ? "en" : null));
                TranslationRecord rec = new TranslationRecord(display, plain, false, true, redundant, srcTag);
                synchronized(LOCK){
                    CACHE.put(key, rec);
                }
                dispatchCallback(callback, TranslationResult.fromRecord(rec));
                return;
            }
        }

        if(auto && isAutoBudgetExhausted()){
            return;
        }

        if(isCircuitOpen()){
            if(!auto){
                long sec = circuitRemainingSeconds();
                dispatchCallback(callback, TranslationResult.error("Translation service busy — try again in " + sec + "s"));
            }
            return;
        }

        if(isDailyLimitReached()){
            long elapsed = System.currentTimeMillis() - dailyLimitTimeMs;
            if(auto || elapsed < MANUAL_LIMIT_RETRY_MS){
                TranslationRecord rec = new TranslationRecord("Daily translation limit reached", "Daily translation limit reached", true, false, false);
                dispatchCallback(callback, TranslationResult.fromRecord(rec));
                return;
            }
        }

        if(!auto){
            if(!tryConsumeManualToken()){
                dispatchCallback(callback, TranslationResult.error("Too many requests — slow down"));
                return;
            }
            synchronized(LOCK){
                if(activeHttpRequests >= MAX_CONCURRENT_HTTP){
                    dispatchCallback(callback, TranslationResult.error("Translation busy — please wait"));
                    return;
                }
            }
        }

        synchronized(LOCK){
            Seq<Cons<TranslationResult>> existing = IN_FLIGHT.get(key);
            if(existing != null){
                if(callback != null) existing.add(callback);
                return;
            }
            Seq<Cons<TranslationResult>> list = new Seq<>(2);
            if(callback != null) list.add(callback);
            IN_FLIGHT.put(key, list);
        }

        if(auto){
            enqueueAutoJob(new AutoJob(key, parsed.body, src, target, mask));
        }else{
            executeHttpRequest(key, parsed.body, src, target, mask, true);
        }
    }

    public static void translateOutgoingAsync(String rawBody, String targetLang, Cons<TranslationResult> callback){
        String body = stripFormatting(rawBody);
        if(body.isEmpty()){
            dispatchCallback(callback, TranslationResult.error("Empty message"));
            return;
        }
        String target = normalizeLangCode(targetLang);
        if(target == null){
            dispatchCallback(callback, TranslationResult.error("Unknown language: " + targetLang));
            return;
        }

        String src = detectScriptLanguage(body);
        GlossaryMaskResult mask = GameGlossary.applyMask(body, src, target);
        if(mask.fullyCovered && (!mask.replacements.isEmpty() || !mask.glossTerms.isEmpty())){
            String plain = GameGlossary.restoreTerms(mask.maskedText, mask.replacements, false);
            if(plain != null){
                dispatchCallback(callback, new TranslationResult(plain, plain, null, true, false));
                return;
            }
        }

        if(isCircuitOpen()){
            dispatchCallback(callback, TranslationResult.error("Translation service busy — try again in " + circuitRemainingSeconds() + "s"));
            return;
        }

        if(isDailyLimitReached()){
            long elapsed = System.currentTimeMillis() - dailyLimitTimeMs;
            if(elapsed < MANUAL_LIMIT_RETRY_MS){
                dispatchCallback(callback, TranslationResult.error("Daily translation limit reached"));
                return;
            }
        }

        if(!tryConsumeManualToken()){
            dispatchCallback(callback, TranslationResult.error("Too many requests — slow down"));
            return;
        }
        synchronized(LOCK){
            if(activeHttpRequests >= MAX_CONCURRENT_HTTP){
                dispatchCallback(callback, TranslationResult.error("Translation busy — please wait"));
                return;
            }
            activeHttpRequests++;
        }

        String query = truncateUtf8Bytes(mask.maskedText, MAX_QUERY_BYTES);
        recordLocalCharsUsed(query.length());
        String srcParam = resolveSourceLangParam(body, src, target, true);
        String url = buildApiUrl(query, srcParam, target, ForkQoL.chatTranslateEmail);

        Http.get(url)
            .timeout(8000)
            .error(err -> {
                synchronized(LOCK){
                    activeHttpRequests = Math.max(0, activeHttpRequests - 1);
                }
                recordNetworkOrServerFailure();
                dispatchCallback(callback, TranslationResult.error("Translation failed"));
            })
            .submit(res -> {
                synchronized(LOCK){
                    activeHttpRequests = Math.max(0, activeHttpRequests - 1);
                }
                int code = res.getStatus().code;
                if(code >= 500){
                    recordNetworkOrServerFailure();
                    dispatchCallback(callback, TranslationResult.error("Translation service error"));
                    return;
                }
                TranslationRecord rec = parseApiResponse(code, res.getResultAsString(), body, mask, srcParam);
                if(rec.error){
                    dispatchCallback(callback, TranslationResult.error(rec.displayText));
                }else{
                    dispatchCallback(callback, new TranslationResult(rec.plainText, rec.plainText, null, false, rec.isRedundant, rec.sourceLang));
                }
            });
    }

    private static void enqueueAutoJob(AutoJob job){
        synchronized(LOCK){
            while(AUTO_QUEUE.size() >= MAX_AUTO_QUEUE){
                AutoJob dropped = AUTO_QUEUE.pollFirst();
                if(dropped != null){
                    completeInFlight(dropped.cacheKey, new TranslationRecord("Skipped (chat busy)", "Skipped (chat busy)", true, false, false));
                }
            }
            AUTO_QUEUE.addLast(job);
            scheduleAutoDrainLocked();
        }
    }

    private static void scheduleAutoDrainLocked(){
        if(autoDrainScheduled) return;
        long now = System.currentTimeMillis();
        long baseWaitMs = Math.max(0L, lastAutoDispatchMs + AUTO_DISPATCH_INTERVAL_MS - now);
        long jitterMs = ThreadLocalRandom.current().nextInt(AUTO_JITTER_MIN_MS, AUTO_JITTER_MAX_MS + 1);
        long waitMs = baseWaitMs + jitterMs;
        autoDrainScheduled = true;
        arc.util.Timer.schedule(ChatTranslator::drainNextAutoJob, waitMs / 1000f);
    }

    private static void drainNextAutoJob(){
        AutoJob job;
        synchronized(LOCK){
            autoDrainScheduled = false;
            job = AUTO_QUEUE.pollFirst();
            if(job == null) return;
            if(isDailyLimitReached()){
                completeInFlight(job.cacheKey, new TranslationRecord("Daily translation limit reached", "Daily translation limit reached", true, false, false));
                failQueuedAutoJobsLocked("Daily translation limit reached");
                return;
            }
            if(isAutoBudgetExhausted() || isCircuitOpen()){
                String reason = isCircuitOpen() ? "Translation service temporarily unavailable" : "Auto-translate daily budget reached";
                completeInFlight(job.cacheKey, new TranslationRecord(reason, reason, true, false, false));
                failQueuedAutoJobsLocked(reason);
                return;
            }
            if(activeHttpRequests >= MAX_CONCURRENT_HTTP){
                AUTO_QUEUE.addFirst(job);
                scheduleAutoDrainLocked();
                return;
            }
            lastAutoDispatchMs = System.currentTimeMillis();
            if(!AUTO_QUEUE.isEmpty()){
                scheduleAutoDrainLocked();
            }
        }
        executeHttpRequest(job.cacheKey, job.originalBody, job.srcLang, job.targetLang, job.mask, true);
    }

    private static void executeHttpRequest(String cacheKey, String originalBody, @Nullable String srcLang, String targetLang, GlossaryMaskResult mask, boolean cacheResult){
        synchronized(LOCK){
            activeHttpRequests++;
        }
        String query = truncateUtf8Bytes(mask.maskedText, MAX_QUERY_BYTES);
        recordLocalCharsUsed(query.length());
        String srcParam = resolveSourceLangParam(originalBody, srcLang, targetLang, false);
        String url = buildApiUrl(query, srcParam, targetLang, ForkQoL.chatTranslateEmail);

        Http.get(url)
            .timeout(8000)
            .error(err -> {
                synchronized(LOCK){
                    activeHttpRequests = Math.max(0, activeHttpRequests - 1);
                }
                recordNetworkOrServerFailure();
                TranslationRecord rec = new TranslationRecord("Translation unavailable", "Translation unavailable", true, false, false);
                if(cacheResult){
                    synchronized(LOCK){
                        CACHE.put(cacheKey, rec);
                    }
                }
                completeInFlight(cacheKey, rec);
            })
            .submit(res -> {
                synchronized(LOCK){
                    activeHttpRequests = Math.max(0, activeHttpRequests - 1);
                }
                int code = res.getStatus().code;
                if(code >= 500){
                    recordNetworkOrServerFailure();
                    TranslationRecord rec = new TranslationRecord("Translation service error", "Translation service error", true, false, false);
                    completeInFlight(cacheKey, rec);
                    return;
                }
                TranslationRecord rec = parseApiResponse(code, res.getResultAsString(), originalBody, mask, srcParam);
                if(cacheResult && !rec.error){
                    synchronized(LOCK){
                        CACHE.put(cacheKey, rec);
                    }
                }
                completeInFlight(cacheKey, rec);
            });
    }

    private static void completeInFlight(String cacheKey, TranslationRecord rec){
        Seq<Cons<TranslationResult>> callbacks;
        synchronized(LOCK){
            callbacks = IN_FLIGHT.remove(cacheKey);
        }
        if(callbacks == null || callbacks.isEmpty()) return;
        TranslationResult result = TranslationResult.fromRecord(rec);
        Runnable run = () -> {
            for(int i = 0; i < callbacks.size; i++){
                callbacks.get(i).get(result);
            }
        };
        if(Core.app != null){
            Core.app.post(run);
        }else{
            run.run();
        }
    }

    private static void dispatchCallback(@Nullable Cons<TranslationResult> callback, TranslationResult result){
        if(callback == null) return;
        if(Core.app != null){
            Core.app.post(() -> callback.get(result));
        }else{
            callback.get(result);
        }
    }

    /**
     * Truncates text at a valid Unicode code-point boundary so its UTF-8 encoding fits within
     * {@code maxBytes} (MyMemory's {@code q} parameter limit is 500 bytes). Also avoids splitting
     * a {@code MNDTR<n>} glossary placeholder token at the cut point.
     */
    public static String truncateUtf8Bytes(@Nullable String s, int maxBytes){
        if(s == null || s.isEmpty() || maxBytes <= 0) return "";
        int bytes = 0;
        int end = 0;
        while(end < s.length()){
            int cp = s.codePointAt(end);
            int cpBytes = cp <= 0x7F ? 1 : cp <= 0x7FF ? 2 : cp <= 0xFFFF ? 3 : 4;
            if(bytes + cpBytes > maxBytes) break;
            bytes += cpBytes;
            end += Character.charCount(cp);
        }
        if(end >= s.length()) return s;
        String cut = s.substring(0, end);
        // If truncation landed inside a trailing MNDTR<digits> token, back up before it.
        int lastToken = cut.lastIndexOf(PLACEHOLDER_PREFIX);
        if(lastToken >= 0){
            boolean trailingDigits = true;
            for(int i = lastToken + PLACEHOLDER_PREFIX.length(); i < cut.length(); i++){
                if(!Character.isDigit(cut.charAt(i))){
                    trailingDigits = false;
                    break;
                }
            }
            if(trailingDigits){
                cut = cut.substring(0, lastToken);
            }
        }
        return cut.trim();
    }

    public static String buildApiUrl(String query, String srcLang, String targetLang, @Nullable String email){
        String safeQuery = truncateUtf8Bytes(query, MAX_QUERY_BYTES);
        StringBuilder sb = new StringBuilder(API_URL.length() + safeQuery.length() * 2 + 48);
        sb.append(API_URL)
            .append("?q=").append(urlEncode(safeQuery))
            .append("&langpair=").append(urlEncode(srcLang + "|" + targetLang));
        if(email != null){
            String trimmed = email.trim();
            if(!trimmed.isEmpty() && trimmed.contains("@")){
                sb.append("&de=").append(urlEncode(trimmed));
            }
        }
        return sb.toString();
    }

    private static String urlEncode(String s){
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    public static boolean isMyMemoryLimitWarning(@Nullable String text){
        if(text == null) return false;
        String upper = text.toUpperCase(Locale.ROOT);
        return upper.contains("MYMEMORY WARNING");
    }

    public static @Nullable String formatShortLangTag(@Nullable String langCode){
        if(langCode == null || langCode.isEmpty()) return null;
        String lower = langCode.trim().toLowerCase(Locale.ROOT);
        if(lower.isEmpty() || lower.equals("autodetect") || lower.equals("auto")) return null;
        int dash = lower.indexOf('-');
        int under = lower.indexOf('_');
        int sep = dash >= 0 ? (under >= 0 ? Math.min(dash, under) : dash) : under;
        String base = sep > 0 ? lower.substring(0, sep) : lower;
        if(base.length() > 3) base = base.substring(0, 2);
        return base.toUpperCase(Locale.ROOT);
    }

    /**
     * Builds the clean in-place translated message: preserves the player's colored sender prefix
     * (e.g. {@code [coral][[Berik][coral]]:[white] }), puts plain white translated text (with warm-gold
     * glossary terms intact), and appends a quiet source-language tag at the end (e.g. {@code [RU]}).
     */
    public static String formatInlineTranslatedMessage(@Nullable String rawMessage, TranslationRecord rec){
        String raw = rawMessage == null ? "" : rawMessage;
        String suffix = (rec.sourceLang != null && !rec.sourceLang.isEmpty())
            ? " [lightgray][" + rec.sourceLang + "][]"
            : "";
        String prefix = extractColoredSenderPrefix(raw);
        if(prefix != null){
            return prefix + "[white]" + rec.displayText + "[]" + suffix;
        }
        return "[white]" + rec.displayText + "[]" + suffix;
    }

    private static @Nullable String extractColoredSenderPrefix(String raw){
        if(raw.isEmpty()) return null;
        int len = raw.length();
        // Look for "]: " or ">: " allowing Mindustry color tags between ]/> and :, and between : and space
        // (e.g. "[coral][[Berik][coral]]:[white] ку").
        for(int i = 0; i < len - 1; i++){
            if(raw.charAt(i) != ':') continue;

            // Confirm the character immediately before ':' (skipping color tags) is ']' or '>'.
            int j = i - 1;
            while(j >= 0 && raw.charAt(j) == ']'){
                int open = raw.lastIndexOf('[', j);
                if(open >= 0){
                    String tag = raw.substring(open, j + 1);
                    if(BRACKET_TAG_PATTERN.matcher(tag).matches() && !(open > 0 && raw.charAt(open - 1) == '[')){
                        j = open - 1;
                        continue;
                    }
                }
                break;
            }
            if(j < 0 || (raw.charAt(j) != ']' && raw.charAt(j) != '>')) continue;

            // Consume optional color tags after ':' and require at least one space separator.
            int end = i + 1;
            while(end < len && raw.charAt(end) == '['){
                int close = raw.indexOf(']', end);
                if(close < 0) break;
                String tag = raw.substring(end, close + 1);
                if(BRACKET_TAG_PATTERN.matcher(tag).matches()){
                    end = close + 1;
                }else{
                    break;
                }
            }
            if(end < len && raw.charAt(end) == ' '){
                return raw.substring(0, end + 1);
            }
        }
        return null;
    }

    public static @Nullable String detectLatinLanguage(@Nullable String text){
        if(text == null || text.isEmpty()) return null;
        String lower = text.toLowerCase(Locale.ROOT);
        if(containsAny(lower, "ñ", "¿", "¡")) return "es";
        if(containsAny(lower, "ã", "õ", "ç") && containsAny(lower, "não", "voce", "você", "obrigado", "ajuda", "preciso")) return "pt";
        if(containsAny(lower, "œ", "ê", "è", "à", "ç")) return "fr";
        if(containsAny(lower, "ß", "ä", "ö", "ü")) return "de";
        if(containsAny(lower, "ł", "ż", "ź", "ą", "ę", "ś", "ć", "ń")) return "pl";
        if(containsAny(lower, "ğ", "ş", "ı", "İ")) return "tr";
        if(containsAny(lower, "đ", "ă", "â", "ư", "ơ", "ệ", "ộ", "ả", "ấ", "ề")) return "vi";
        if(looksLikeEnglish(text)) return "en";
        return null;
    }

    private static boolean containsAny(String s, String... tokens){
        for(String t : tokens){
            if(s.contains(t)) return true;
        }
        return false;
    }

    /**
     * Resolves a concrete ISO source language for MyMemory's {@code langpair} parameter,
     * avoiding {@code Autodetect|...} which MyMemory's GET API frequently rejects.
     */
    public static String resolveSourceLangParam(@Nullable String body, @Nullable String scriptLang, String targetLang, boolean outgoing){
        if(scriptLang != null && !scriptLang.isEmpty()) return scriptLang;
        String latin = detectLatinLanguage(body);
        if(latin != null && !latin.equalsIgnoreCase(targetLang)) return latin;
        if(outgoing || !"en".equalsIgnoreCase(targetLang)){
            String gameLocale = null;
            if(Core.bundle != null && Core.bundle.getLocale() != null){
                gameLocale = normalizeLangCode(Core.bundle.getLocale().toString());
            }
            if(gameLocale != null && !gameLocale.equalsIgnoreCase(targetLang)
                && !gameLocale.startsWith("zh") && !gameLocale.equals("ja") && !gameLocale.equals("ko")
                && !gameLocale.equals("ru") && !gameLocale.equals("uk") && !gameLocale.equals("ar")
                && !gameLocale.equals("th") && !gameLocale.equals("el") && !gameLocale.equals("hi")){
                return gameLocale;
            }
            if(!"en".equalsIgnoreCase(targetLang)) return "en";
        }
        return "Autodetect";
    }

    private static String jvalString(@Nullable Jval obj, String key, String fallback){
        if(obj == null || !obj.isObject()) return fallback;
        Jval v = obj.get(key);
        if(v == null || v.isNull()) return fallback;
        if(v.isString()) return v.asString();
        if(v.isNumber() || v.isBoolean()) return v.toString();
        return fallback;
    }

    private static boolean jvalBool(@Nullable Jval obj, String key, boolean fallback){
        if(obj == null || !obj.isObject()) return fallback;
        Jval v = obj.get(key);
        if(v == null || v.isNull()) return fallback;
        if(v.isBoolean()) return v.asBool();
        if(v.isNumber()) return v.asInt() != 0;
        if(v.isString()) return "true".equalsIgnoreCase(v.asString());
        return fallback;
    }

    public static TranslationRecord parseApiResponse(int httpCode, @Nullable String jsonBody, String originalBody, @Nullable GlossaryMaskResult mask){
        return parseApiResponse(httpCode, jsonBody, originalBody, mask, null);
    }

    public static TranslationRecord parseApiResponse(int httpCode, @Nullable String jsonBody, String originalBody, @Nullable GlossaryMaskResult mask, @Nullable String detectedSrcLang){
        if(httpCode == 429){
            recordDailyLimitHit();
            return new TranslationRecord("Daily translation limit reached", "Daily translation limit reached", true, false, false);
        }
        if(httpCode >= 500){
            recordNetworkOrServerFailure();
            return new TranslationRecord("Translation service error", "Translation service error", true, false, false);
        }
        if(jsonBody == null || jsonBody.isEmpty()){
            return new TranslationRecord("Empty translation response", "Empty translation response", true, false, false);
        }
        try{
            Jval root = Jval.read(jsonBody);
            int status = 200;
            Jval statusVal = root.get("responseStatus");
            if(statusVal != null && !statusVal.isNull()){
                if(statusVal.isNumber()){
                    status = statusVal.asInt();
                }else if(statusVal.isString()){
                    status = Strings.parseInt(statusVal.asString(), 200);
                }
            }
            Jval data = root.get("responseData");
            String translated = (data != null && data.isObject()) ? jvalString(data, "translatedText", "") : "";
            boolean quotaFinished = jvalBool(root, "quotaFinished", false);
            if(quotaFinished || status == 429 || isMyMemoryLimitWarning(translated)){
                recordDailyLimitHit();
                return new TranslationRecord("Daily translation limit reached", "Daily translation limit reached", true, false, false);
            }
            String upperTranslated = translated.toUpperCase(Locale.ROOT);
            if(upperTranslated.contains("INVALID LANGUAGE PAIR") || upperTranslated.contains("PLEASE SELECT TWO DISTINCT LANGUAGES")){
                return new TranslationRecord("Unsupported language pair", "Unsupported language pair", true, false, false);
            }
            if(status >= 400){
                String details = jvalString(root, "responseDetails", "Translation failed");
                return new TranslationRecord(details, details, true, false, false);
            }

            // Prefer MyMemory's Neural MT match ("created-by": "MT!") over noisy crowdsourced TM strings
            // so short slang (e.g. Russian "ку" = "hi") isn't replaced by unrelated software UI sentences.
            String mtTranslation = null;
            String mtSource = null;
            String firstMatchSource = null;
            Jval matches = root.get("matches");
            if(matches != null && matches.isArray()){
                for(Jval m : matches.asArray()){
                    if(m == null || !m.isObject()) continue;
                    String mSrc = jvalString(m, "source", "");
                    if(firstMatchSource == null && !mSrc.isEmpty()){
                        firstMatchSource = mSrc;
                    }
                    String creator = jvalString(m, "created-by", "");
                    if("MT!".equalsIgnoreCase(creator)){
                        String candidate = jvalString(m, "translation", "");
                        if(!candidate.trim().isEmpty() && !isMyMemoryLimitWarning(candidate)){
                            mtTranslation = candidate;
                            if(!mSrc.isEmpty()) mtSource = mSrc;
                            break;
                        }
                    }
                }
            }

            if(mtTranslation != null){
                translated = mtTranslation;
            }else if(translated != null && originalBody != null && originalBody.trim().length() <= 5 && translated.trim().length() > 24){
                resetCircuitBreaker();
                return new TranslationRecord("No reliable translation", "No reliable translation", true, false, false);
            }

            if(translated == null || translated.trim().isEmpty()){
                String details = jvalString(root, "responseDetails", "Translation failed");
                return new TranslationRecord(details, details, true, false, false);
            }

            String srcTag = formatShortLangTag(detectedSrcLang);
            if(srcTag == null) srcTag = formatShortLangTag(mtSource);
            if(srcTag == null) srcTag = formatShortLangTag(firstMatchSource);

            resetCircuitBreaker();
            translated = decodeHtmlEntities(translated).trim();
            String display = translated;
            String plain = translated;
            if(mask != null && !mask.replacements.isEmpty()){
                String restoredDisplay = GameGlossary.restoreTerms(translated, mask.replacements, true);
                String restoredPlain = GameGlossary.restoreTerms(translated, mask.replacements, false);
                if(restoredDisplay != null && restoredPlain != null){
                    display = restoredDisplay;
                    plain = restoredPlain;
                }else{
                    // Remove any stray unexpanded placeholder tokens rather than leaking them.
                    String cleaned = PLACEHOLDER_PATTERN.matcher(translated).replaceAll("").trim();
                    display = cleaned;
                    plain = cleaned;
                }
            }
            if(mask != null && !mask.glossTerms.isEmpty()){
                display = GameGlossary.applyGlossAnnotations(display, mask.glossTerms, true);
                plain = GameGlossary.applyGlossAnnotations(plain, mask.glossTerms, false);
            }
            boolean redundant = plain.trim().equalsIgnoreCase(originalBody.trim());
            return new TranslationRecord(display, plain, false, false, redundant, srcTag);
        }catch(Throwable e){
            return new TranslationRecord("Invalid translation response", "Invalid translation response", true, false, false);
        }
    }

    public static String decodeHtmlEntities(@Nullable String s){
        if(s == null || s.indexOf('&') < 0) return s == null ? "" : s;
        String out = s
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&#039;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&");

        Matcher dec = HTML_NUMERIC_DEC.matcher(out);
        if(dec.find()){
            StringBuffer sb = new StringBuffer();
            dec.reset();
            while(dec.find()){
                int cp = Strings.parseInt(dec.group(1), -1);
                String rep = (cp > 0 && cp <= Character.MAX_CODE_POINT) ? new String(Character.toChars(cp)) : dec.group(0);
                dec.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
            dec.appendTail(sb);
            out = sb.toString();
        }

        Matcher hex = HTML_NUMERIC_HEX.matcher(out);
        if(hex.find()){
            StringBuffer sb = new StringBuffer();
            hex.reset();
            while(hex.find()){
                int cp;
                try{
                    cp = Integer.parseInt(hex.group(1), 16);
                }catch(NumberFormatException e){
                    cp = -1;
                }
                String rep = (cp > 0 && cp <= Character.MAX_CODE_POINT) ? new String(Character.toChars(cp)) : hex.group(0);
                hex.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
            hex.appendTail(sb);
            out = sb.toString();
        }
        return out;
    }

    // ---- Outgoing /tr command parser ----

    public static @Nullable OutgoingTranslateCommand parseOutgoingTranslateCommand(@Nullable String raw, @Nullable String modePrefix){
        if(raw == null) return null;
        String trimmed = raw.trim();
        if(trimmed.isEmpty()) return null;

        String chatPrefix = "";
        String rest = trimmed;
        if(modePrefix != null && !modePrefix.isEmpty() && rest.startsWith(modePrefix)){
            String afterMode = rest.substring(modePrefix.length()).trim();
            if(afterMode.equals("/tr") || afterMode.startsWith("/tr ")){
                chatPrefix = modePrefix.endsWith(" ") ? modePrefix : modePrefix + " ";
                rest = afterMode;
            }
        }

        if(!rest.equals("/tr") && !rest.startsWith("/tr ")){
            return null;
        }

        String args = rest.length() > 3 ? rest.substring(3).trim() : "";
        int space = args.indexOf(' ');
        if(args.isEmpty() || space <= 0){
            return new OutgoingTranslateCommand(chatPrefix, args, null, "", false);
        }
        String rawLang = args.substring(0, space).trim();
        String body = args.substring(space + 1).trim();
        if(body.isEmpty()){
            return new OutgoingTranslateCommand(chatPrefix, rawLang, null, "", false);
        }
        String target = normalizeLangCode(rawLang);
        return new OutgoingTranslateCommand(chatPrefix, rawLang, target, body, target != null);
    }

    public static String getShortBadgeCode(@Nullable String code){
        if(code == null || code.isEmpty()) return "";
        if(code.equalsIgnoreCase("zh-CN")) return "ZH";
        if(code.equalsIgnoreCase("zh-TW")) return "TW";
        int dash = code.indexOf('-');
        String base = dash > 0 ? code.substring(0, dash) : code;
        return base.toUpperCase(Locale.ROOT);
    }

    public static @Nullable LanguageOption getLanguageOption(@Nullable String code){
        String norm = normalizeLangCode(code);
        return norm != null ? LANG_BY_CODE.get(norm) : null;
    }

    public static @Nullable OutgoingTranslateCommand resolveOutgoingTranslate(
        @Nullable String raw,
        @Nullable String modePrefix,
        @Nullable String defaultSendLang
    ){
        OutgoingTranslateCommand explicit = parseOutgoingTranslateCommand(raw, modePrefix);
        if(explicit != null) return explicit;
        if(defaultSendLang == null || defaultSendLang.trim().isEmpty()) return null;
        String target = normalizeLangCode(defaultSendLang.trim());
        if(target == null) return null;
        if(raw == null) return null;
        String trimmed = raw.trim();
        if(trimmed.isEmpty()) return null;

        String chatPrefix = "";
        String body = trimmed;
        if(trimmed.startsWith("/t ")){
            chatPrefix = "/t ";
            body = trimmed.substring(3).trim();
        }else if(trimmed.startsWith("/a ")){
            chatPrefix = "/a ";
            body = trimmed.substring(3).trim();
        }else if(modePrefix != null && !modePrefix.isEmpty() && trimmed.startsWith(modePrefix)){
            String p = modePrefix.endsWith(" ") ? modePrefix : modePrefix + " ";
            if(trimmed.startsWith(p)){
                chatPrefix = p;
                body = trimmed.substring(p.length()).trim();
            }
        }

        if(body.isEmpty() || body.startsWith("/")) return null;
        return new OutgoingTranslateCommand(chatPrefix, target, target, body, true);
    }

    // ---- Data types ----

    public static final class LanguageOption{
        public final String code;
        public final String displayName;
        public final @Nullable String bundleSuffix;

        public LanguageOption(String code, String displayName, @Nullable String bundleSuffix){
            this.code = code;
            this.displayName = displayName;
            this.bundleSuffix = bundleSuffix;
        }
    }

    public static final class ParsedMessage{
        public final boolean isPlayerMessage;
        public final String sender;
        public final String body;

        public ParsedMessage(boolean isPlayerMessage, String sender, String body){
            this.isPlayerMessage = isPlayerMessage;
            this.sender = sender;
            this.body = body;
        }
    }

    public static final class TranslationRecord{
        public final String displayText;
        public final String plainText;
        public final boolean error;
        public final boolean fromGlossaryOnly;
        public final boolean isRedundant;
        public final @Nullable String sourceLang;

        public TranslationRecord(String displayText, String plainText, boolean error, boolean fromGlossaryOnly, boolean isRedundant){
            this(displayText, plainText, error, fromGlossaryOnly, isRedundant, null);
        }

        public TranslationRecord(String displayText, String plainText, boolean error, boolean fromGlossaryOnly, boolean isRedundant, @Nullable String sourceLang){
            this.displayText = displayText;
            this.plainText = plainText;
            this.error = error;
            this.fromGlossaryOnly = fromGlossaryOnly;
            this.isRedundant = isRedundant;
            this.sourceLang = sourceLang;
        }
    }

    public static final class TranslationResult{
        public final String displayText;
        public final String plainText;
        public final @Nullable String error;
        public final boolean fromGlossaryOnly;
        public final boolean isRedundant;
        public final @Nullable String sourceLang;

        public TranslationResult(String displayText, String plainText, @Nullable String error, boolean fromGlossaryOnly, boolean isRedundant){
            this(displayText, plainText, error, fromGlossaryOnly, isRedundant, null);
        }

        public TranslationResult(String displayText, String plainText, @Nullable String error, boolean fromGlossaryOnly, boolean isRedundant, @Nullable String sourceLang){
            this.displayText = displayText;
            this.plainText = plainText;
            this.error = error;
            this.fromGlossaryOnly = fromGlossaryOnly;
            this.isRedundant = isRedundant;
            this.sourceLang = sourceLang;
        }

        public static TranslationResult error(String message){
            return new TranslationResult(message, message, message, false, false, null);
        }

        public static TranslationResult fromRecord(TranslationRecord rec){
            return new TranslationResult(rec.displayText, rec.plainText, rec.error ? rec.displayText : null, rec.fromGlossaryOnly, rec.isRedundant, rec.sourceLang);
        }
    }

    public static final class OutgoingTranslateCommand{
        public final String chatPrefix;
        public final String rawLang;
        public final @Nullable String targetLang;
        public final String body;
        public final boolean valid;

        public OutgoingTranslateCommand(String chatPrefix, String rawLang, @Nullable String targetLang, String body, boolean valid){
            this.chatPrefix = chatPrefix;
            this.rawLang = rawLang;
            this.targetLang = targetLang;
            this.body = body;
            this.valid = valid;
        }
    }

    public static final class GlossaryMaskResult{
        public final String maskedText;
        public final Seq<String> replacements;
        public final Seq<String> glossTerms;
        public final boolean fullyCovered;

        public GlossaryMaskResult(String maskedText, Seq<String> replacements, boolean fullyCovered){
            this(maskedText, replacements, new Seq<>(0), fullyCovered);
        }

        public GlossaryMaskResult(String maskedText, Seq<String> replacements, Seq<String> glossTerms, boolean fullyCovered){
            this.maskedText = maskedText;
            this.replacements = replacements;
            this.glossTerms = glossTerms;
            this.fullyCovered = fullyCovered;
        }
    }

    private static final class AutoJob{
        final String cacheKey;
        final String originalBody;
        final @Nullable String srcLang;
        final String targetLang;
        final GlossaryMaskResult mask;

        AutoJob(String cacheKey, String originalBody, @Nullable String srcLang, String targetLang, GlossaryMaskResult mask){
            this.cacheKey = cacheKey;
            this.originalBody = originalBody;
            this.srcLang = srcLang;
            this.targetLang = targetLang;
            this.mask = mask;
        }
    }

    private static final class OwnMessage{
        final String body;
        final long timeMs;

        OwnMessage(String body, long timeMs){
            this.body = body;
            this.timeMs = timeMs;
        }
    }

    // ---- Built-in Game Term Glossary ----

    public static final class GameGlossary{
        private static final ObjectMap<String, ObjectMap<String, String>> KEY_TO_TERM = new ObjectMap<>();
        private static final ObjectMap<String, Seq<TermEntry>> SORTED_TERMS = new ObjectMap<>();
        private static @Nullable Seq<TermEntry> mergedLatinForeignTerms;

        private GameGlossary(){
        }

        public static synchronized void clear(){
            KEY_TO_TERM.clear();
            SORTED_TERMS.clear();
            mergedLatinForeignTerms = null;
        }

        public static synchronized ObjectMap<String, String> loadKeyToTerm(String langCode){
            String norm = normalizeLangCode(langCode);
            if(norm == null) return ObjectMap.of();
            ObjectMap<String, String> cached = KEY_TO_TERM.get(norm);
            if(cached != null) return cached;

            ObjectMap<String, String> out = new ObjectMap<>();
            LanguageOption opt = LANG_BY_CODE.get(norm);
            if(opt != null && opt.bundleSuffix != null){
                String path = opt.bundleSuffix.isEmpty()
                    ? "bundles/bundle.properties"
                    : "bundles/bundle_" + opt.bundleSuffix + ".properties";
                ObjectMap<String, String> rawProps = loadPropertiesFile(path);
                for(ObjectMap.Entry<String, String> e : rawProps){
                    if(e.key != null && e.value != null && GLOSSARY_KEY_PATTERN.matcher(e.key).matches()){
                        String clean = stripFormatting(e.value);
                        if(!clean.isEmpty()){
                            out.put(e.key, clean);
                        }
                    }
                }
            }
            KEY_TO_TERM.put(norm, out);
            return out;
        }

        private static ObjectMap<String, String> loadPropertiesFile(String internalPath){
            ObjectMap<String, String> map = new ObjectMap<>();
            Reader reader = null;
            try{
                if(Core.files != null){
                    Fi fi = Core.files.internal(internalPath);
                    if(fi != null && fi.exists()){
                        reader = fi.reader("UTF-8");
                    }
                }
                if(reader == null){
                    InputStream is = ChatTranslator.class.getClassLoader().getResourceAsStream(internalPath);
                    if(is != null){
                        reader = new InputStreamReader(is, StandardCharsets.UTF_8);
                    }
                }
                if(reader == null){
                    File local = new File("core/assets/" + internalPath);
                    if(!local.exists()){
                        local = new File("../core/assets/" + internalPath);
                    }
                    if(local.exists()){
                        reader = new InputStreamReader(new FileInputStream(local), StandardCharsets.UTF_8);
                    }
                }
                if(reader != null){
                    PropertiesUtils.load(map, reader);
                }
            }catch(Throwable ignored){
            }finally{
                Streams.close(reader);
            }
            return map;
        }

        private static synchronized Seq<TermEntry> getSortedTerms(String langCode){
            String norm = normalizeLangCode(langCode);
            if(norm == null) return new Seq<>(0);
            Seq<TermEntry> cached = SORTED_TERMS.get(norm);
            if(cached != null) return cached;

            ObjectMap<String, String> map = loadKeyToTerm(norm);
            Seq<TermEntry> list = new Seq<>(map.size);
            ObjectSet<String> seen = new ObjectSet<>();
            for(ObjectMap.Entry<String, String> e : map){
                String term = e.value;
                if(term == null) continue;
                boolean cjk = hasCjk(term);
                if(cjk){
                    if(term.length() < 2) continue;
                }else{
                    if(term.length() < 3) continue;
                    String lower = term.toLowerCase(Locale.ROOT);
                    if(AMBIGUOUS_HOMOGRAPHS.contains(lower)) continue;
                }
                String dedupKey = cjk ? term : term.toLowerCase(Locale.ROOT);
                if(!seen.add(dedupKey)) continue;
                boolean isSingleWord = term.indexOf(' ') < 0 && term.indexOf('-') < 0;
                boolean glossOnly = !cjk && isSingleWord && !DIRECT_SINGLE_WORD_TERMS.contains(term.toLowerCase(Locale.ROOT));
                list.add(new TermEntry(e.key, term, cjk ? term : term.toLowerCase(Locale.ROOT), !cjk, glossOnly));
            }
            list.sort((a, b) -> Integer.compare(b.term.length(), a.term.length()));
            SORTED_TERMS.put(norm, list);
            return list;
        }

        private static synchronized Seq<TermEntry> getMergedLatinForeignTerms(){
            if(mergedLatinForeignTerms != null) return mergedLatinForeignTerms;
            ObjectMap<String, String> enMap = loadKeyToTerm("en");
            ObjectSet<String> enLowerValues = new ObjectSet<>();
            for(String v : enMap.values()){
                enLowerValues.add(v.toLowerCase(Locale.ROOT));
            }
            Seq<TermEntry> out = new Seq<>();
            ObjectSet<String> seen = new ObjectSet<>();
            for(String code : LATIN_FOREIGN_GLOSSARY_CODES){
                Seq<TermEntry> terms = getSortedTerms(code);
                for(int i = 0; i < terms.size; i++){
                    TermEntry te = terms.get(i);
                    if(enLowerValues.contains(te.matchText) || AMBIGUOUS_HOMOGRAPHS.contains(te.matchText)){
                        continue;
                    }
                    if(seen.add(te.matchText)){
                        out.add(te);
                    }
                }
            }
            out.sort((a, b) -> Integer.compare(b.term.length(), a.term.length()));
            mergedLatinForeignTerms = out;
            return out;
        }

        private static boolean hasCjk(String s){
            for(int i = 0; i < s.length(); ){
                int cp = s.codePointAt(i);
                i += Character.charCount(cp);
                if(isHan(cp) || isKana(cp) || isHangul(cp) || (cp >= 0x0E00 && cp <= 0x0E7F)){
                    return true;
                }
            }
            return false;
        }

        private static boolean isWordChar(char c){
            return Character.isLetterOrDigit(c) || c == '_';
        }

        public static GlossaryMaskResult applyMask(String text, @Nullable String srcLang, String targetLang){
            if(!ForkQoL.chatTranslateGlossary || text == null || text.isEmpty()){
                return new GlossaryMaskResult(text == null ? "" : text, new Seq<>(0), false);
            }
            String normTarget = normalizeLangCode(targetLang);
            if(normTarget == null) return new GlossaryMaskResult(text, new Seq<>(0), false);
            ObjectMap<String, String> targetMap = loadKeyToTerm(normTarget);
            if(targetMap.isEmpty()){
                return new GlossaryMaskResult(text, new Seq<>(0), false);
            }

            Seq<TermEntry> sourceTerms;
            if(srcLang != null){
                sourceTerms = getSortedTerms(srcLang);
            }else if(!normTarget.equals("en")){
                sourceTerms = getSortedTerms("en");
            }else{
                sourceTerms = getMergedLatinForeignTerms();
            }
            if(sourceTerms.isEmpty()){
                return new GlossaryMaskResult(text, new Seq<>(0), false);
            }

            String lowerInput = text.toLowerCase(Locale.ROOT);
            int len = text.length();
            boolean[] matched = new boolean[len];
            Seq<MatchSpan> spans = new Seq<>();

            for(int i = 0; i < sourceTerms.size; i++){
                TermEntry te = sourceTerms.get(i);
                String targetTerm = targetMap.get(te.key);
                if(targetTerm == null || targetTerm.isEmpty()) continue;
                int tLen = te.term.length();
                if(tLen > len) continue;

                String haystack = te.needsWordBoundary ? lowerInput : text;
                String needle = te.matchText;
                int from = 0;
                while(from <= len - tLen){
                    int idx = haystack.indexOf(needle, from);
                    if(idx < 0) break;
                    from = idx + 1;

                    // Verify word boundaries for alphabetic scripts.
                    if(te.needsWordBoundary){
                        if(idx > 0 && isWordChar(text.charAt(idx - 1))) continue;
                        if(idx + tLen < len && isWordChar(text.charAt(idx + tLen))) continue;
                    }

                    boolean overlap = false;
                    for(int k = idx; k < idx + tLen; k++){
                        if(matched[k]){
                            overlap = true;
                            break;
                        }
                    }
                    if(overlap) continue;

                    for(int k = idx; k < idx + tLen; k++){
                        matched[k] = true;
                    }
                    spans.add(new MatchSpan(idx, idx + tLen, targetTerm, te.glossOnly));
                }
            }

            if(spans.isEmpty()){
                return new GlossaryMaskResult(text, new Seq<>(0), new Seq<>(0), false);
            }

            spans.sort((a, b) -> Integer.compare(a.start, b.start));
            // Check whether the entire message is purely recognized game terms (+ punctuation/whitespace)
            boolean hasUnmatchedContent = false;
            int checkCursor = 0;
            for(int i = 0; i < spans.size; i++){
                MatchSpan sp = spans.get(i);
                if(sp.start > checkCursor && hasMeaningfulContent(text.substring(checkCursor, sp.start))){
                    hasUnmatchedContent = true;
                    break;
                }
                checkCursor = sp.end;
            }
            if(!hasUnmatchedContent && checkCursor < len && hasMeaningfulContent(text.substring(checkCursor))){
                hasUnmatchedContent = true;
            }

            StringBuilder masked = new StringBuilder(len + spans.size * 8);
            Seq<String> replacements = new Seq<>(spans.size);
            Seq<String> glossTerms = new Seq<>(4);
            ObjectSet<String> seenGloss = new ObjectSet<>();
            int cursor = 0;

            for(int i = 0; i < spans.size; i++){
                MatchSpan sp = spans.get(i);
                if(sp.start > cursor){
                    masked.append(text, cursor, sp.start);
                }
                // Pure-glossary messages (no surrounding prose) resolve directly offline even for Tier-2 terms.
                // In mixed sentences, Tier-1 terms are masked inline (MNDTR<n>) while Tier-2 terms stay
                // untouched for natural MT and become smart post-translation gold glosses.
                if(!sp.glossOnly || !hasUnmatchedContent){
                    if(masked.length() > 0 && isWordChar(masked.charAt(masked.length() - 1))){
                        masked.append(' ');
                    }
                    masked.append(PLACEHOLDER_PREFIX).append(replacements.size);
                    if(sp.end < len && isWordChar(text.charAt(sp.end))){
                        masked.append(' ');
                    }
                    replacements.add(sp.targetTerm);
                }else{
                    masked.append(text, sp.start, sp.end);
                    String dedupKey = sp.targetTerm.toLowerCase(Locale.ROOT);
                    if(seenGloss.add(dedupKey)){
                        glossTerms.add(sp.targetTerm);
                    }
                }
                cursor = sp.end;
            }
            if(cursor < len){
                masked.append(text, cursor, len);
            }

            return new GlossaryMaskResult(masked.toString(), replacements, glossTerms, !hasUnmatchedContent);
        }

        /**
         * Post-processes a translated string for Tier-2 hybrid glossary terms:
         * if a matched game term already appears in the translation, highlights it inline in gold (when
         * {@code highlight} is true); otherwise appends missing official game terms cleanly in parentheses.
         */
        public static String applyGlossAnnotations(String translated, Seq<String> glossTerms, boolean highlight){
            if(translated == null || glossTerms == null || glossTerms.isEmpty()) return translated == null ? "" : translated;
            String out = translated;
            Seq<String> missing = new Seq<>(glossTerms.size);

            for(int i = 0; i < glossTerms.size; i++){
                String term = glossTerms.get(i);
                if(term == null || term.isEmpty()) continue;
                int hitIdx = findTermIndex(out, term);
                if(hitIdx >= 0){
                    if(highlight && !isInsideGoldHighlight(out, hitIdx)){
                        String matchedSlice = out.substring(hitIdx, hitIdx + term.length());
                        out = out.substring(0, hitIdx) + GLOSSARY_HIGHLIGHT_COLOR + matchedSlice + SUBLINE_COLOR + out.substring(hitIdx + term.length());
                    }
                }else{
                    missing.add(term);
                }
            }

            if(missing.isEmpty()) return out;
            StringBuilder gloss = new StringBuilder();
            for(int i = 0; i < missing.size; i++){
                if(i > 0) gloss.append(" \u00B7 ");
                gloss.append(missing.get(i));
            }
            if(highlight){
                return out + " " + GLOSSARY_HIGHLIGHT_COLOR + "(" + gloss + ")" + SUBLINE_COLOR;
            }
            return out + " (" + gloss + ")";
        }

        private static int findTermIndex(String text, String term){
            boolean cjk = hasCjk(term);
            String hay = cjk ? text : text.toLowerCase(Locale.ROOT);
            String needle = cjk ? term : term.toLowerCase(Locale.ROOT);
            int tLen = needle.length();
            int len = hay.length();
            int from = 0;
            while(from <= len - tLen){
                int idx = hay.indexOf(needle, from);
                if(idx < 0) return -1;
                from = idx + 1;
                if(!cjk){
                    if(idx > 0 && isWordChar(text.charAt(idx - 1))) continue;
                    if(idx + tLen < len && isWordChar(text.charAt(idx + tLen))) continue;
                }
                return idx;
            }
            return -1;
        }

        private static boolean isInsideGoldHighlight(String text, int index){
            int lastGold = text.lastIndexOf(GLOSSARY_HIGHLIGHT_COLOR, index);
            if(lastGold < 0) return false;
            int lastClose = text.lastIndexOf(SUBLINE_COLOR, index);
            return lastGold > lastClose;
        }

        private static boolean hasMeaningfulContent(String gap){
            for(int i = 0; i < gap.length(); i++){
                char c = gap.charAt(i);
                if(Character.isLetterOrDigit(c)) return true;
            }
            return false;
        }

        public static @Nullable String restoreTerms(String translated, Seq<String> replacements, boolean highlight){
            if(replacements == null || replacements.isEmpty()) return translated;
            boolean[] used = new boolean[replacements.size];
            Matcher m = PLACEHOLDER_PATTERN.matcher(translated);
            StringBuffer sb = new StringBuffer();
            while(m.find()){
                int idx = Strings.parseInt(m.group(1), -1);
                if(idx < 0 || idx >= replacements.size) return null;
                used[idx] = true;
                String term = replacements.get(idx);
                String rep = highlight ? (GLOSSARY_HIGHLIGHT_COLOR + term + SUBLINE_COLOR) : term;
                m.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
            m.appendTail(sb);
            for(boolean u : used){
                if(!u) return null;
            }
            return sb.toString();
        }

        private static final class TermEntry{
            final String key;
            final String term;
            final String matchText;
            final boolean needsWordBoundary;
            final boolean glossOnly;

            TermEntry(String key, String term, String matchText, boolean needsWordBoundary, boolean glossOnly){
                this.key = key;
                this.term = term;
                this.matchText = matchText;
                this.needsWordBoundary = needsWordBoundary;
                this.glossOnly = glossOnly;
            }
        }

        private static final class MatchSpan{
            final int start;
            final int end;
            final String targetTerm;
            final boolean glossOnly;

            MatchSpan(int start, int end, String targetTerm, boolean glossOnly){
                this.start = start;
                this.end = end;
                this.targetTerm = targetTerm;
                this.glossOnly = glossOnly;
            }
        }
    }
}
