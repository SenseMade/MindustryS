package mindustry.launcher;

import java.io.*;
import java.nio.charset.*;
import java.util.*;

/**
 * Pure Java 8 UTF-8 localization loader for MindustryS Launcher (EN / ZH_CN / RU).
 */
public final class LauncherI18n{
    public static final String LANG_EN = "en";
    public static final String LANG_ZH = "zh_CN";
    public static final String LANG_RU = "ru";

    private static final String[] SUPPORTED = {LANG_EN, LANG_ZH, LANG_RU};

    private static String currentLang = detectSystemLanguage();
    private static Properties fallbackBundle = loadProperties(LANG_EN);
    private static Properties activeBundle = loadProperties(currentLang);

    private LauncherI18n(){
    }

    public static String detectSystemLanguage(){
        return detectLanguageForLocale(Locale.getDefault());
    }

    static String detectLanguageForLocale(Locale locale){
        if(locale == null) return LANG_EN;
        String lang = locale.getLanguage();
        if("zh".equalsIgnoreCase(lang)) return LANG_ZH;
        if("ru".equalsIgnoreCase(lang)) return LANG_RU;
        return LANG_EN;
    }

    public static String normalizeLanguage(String raw){
        if(raw == null || raw.trim().isEmpty()) return "";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if(lower.startsWith("zh")) return LANG_ZH;
        if(lower.startsWith("ru")) return LANG_RU;
        if(lower.startsWith("en")) return LANG_EN;
        return "";
    }

    public static void applyConfigLanguage(String configLanguage){
        String norm = normalizeLanguage(configLanguage);
        setLanguage(norm.isEmpty() ? detectSystemLanguage() : norm);
    }

    public static synchronized void setLanguage(String lang){
        String norm = normalizeLanguage(lang);
        if(norm.isEmpty()) norm = LANG_EN;
        currentLang = norm;
        if(fallbackBundle == null || fallbackBundle.isEmpty()){
            fallbackBundle = loadProperties(LANG_EN);
        }
        activeBundle = LANG_EN.equals(norm) ? fallbackBundle : loadProperties(norm);
    }

    public static synchronized String getLanguage(){
        return currentLang;
    }

    public static boolean isChinese(){
        return LANG_ZH.equals(getLanguage());
    }

    public static String nextLanguage(String lang){
        String norm = normalizeLanguage(lang);
        for(int i = 0; i < SUPPORTED.length; i++){
            if(SUPPORTED[i].equals(norm)){
                return SUPPORTED[(i + 1) % SUPPORTED.length];
            }
        }
        return LANG_ZH;
    }

    public static String shortBadge(String lang){
        String norm = normalizeLanguage(lang);
        if(LANG_ZH.equals(norm)) return "\u4E2D\u6587";
        if(LANG_RU.equals(norm)) return "RU";
        return "EN";
    }

    public static String tr(String key){
        Properties act = activeBundle;
        String val = act != null ? act.getProperty(key) : null;
        if(val != null) return val;
        Properties fb = fallbackBundle;
        val = fb != null ? fb.getProperty(key) : null;
        return val != null ? val : key;
    }

    public static String trf(String key, Object... args){
        String out = tr(key);
        if(args != null){
            for(int i = 0; i < args.length; i++){
                out = out.replace("{" + i + "}", args[i] == null ? "" : String.valueOf(args[i]));
            }
        }
        return out;
    }

    static Properties loadProperties(String lang){
        Properties props = new Properties();
        String path = "/launcher_" + lang + ".properties";
        try(InputStream in = LauncherI18n.class.getResourceAsStream(path)){
            if(in != null){
                try(Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)){
                    props.load(r);
                }
            }
        }catch(IOException ignored){
        }
        return props;
    }
}
