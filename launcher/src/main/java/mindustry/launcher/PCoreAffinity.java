package mindustry.launcher;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.concurrent.*;

/**
 * Resolves and caches Windows hybrid CPU Performance-Core affinity masks once per CPU model.
 */
public final class PCoreAffinity{
    private PCoreAffinity(){
    }

    public static String currentCpuKey(){
        String id = System.getenv("PROCESSOR_IDENTIFIER");
        String procs = System.getenv("NUMBER_OF_PROCESSORS");
        if(id == null) id = System.getProperty("os.arch", "unknown");
        if(procs == null) procs = Integer.toString(Runtime.getRuntime().availableProcessors());
        return id + ":" + procs;
    }

    public static String resolveMask(LauncherConfig config, Path dataDir, Path configFile){
        if(config == null || !config.preferPCores || !SteamLocator.isWindows()){
            return "";
        }

        String cpuKey = currentCpuKey();
        if(cpuKey.equals(config.cachedCpuId) && config.cachedPCoreMask != null){
            return config.cachedPCoreMask;
        }

        String detected = runDetectionScript(dataDir);
        config.cachedCpuId = cpuKey;
        config.cachedPCoreMask = detected;
        if(configFile != null){
            try{
                config.save(configFile);
            }catch(IOException ignored){
            }
        }
        return detected;
    }

    private static String runDetectionScript(Path dataDir){
        try(InputStream in = PCoreAffinity.class.getResourceAsStream("/detect-pcores.ps1")){
            if(in == null) return "";
            Files.createDirectories(dataDir);
            Path script = dataDir.resolve("detect-pcores.ps1");
            Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);

            Process proc = new ProcessBuilder(
                "powershell", "-NoProfile", "-WindowStyle", "Hidden", "-ExecutionPolicy", "Bypass", "-File", script.toAbsolutePath().toString()
            ).redirectErrorStream(true).start();

            if(!proc.waitFor(8, TimeUnit.SECONDS)){
                proc.destroyForcibly();
                return "";
            }
            if(proc.exitValue() != 0) return "";

            String out = SteamLocator.readAllUtf8(proc.getInputStream()).trim();
            return isValidHexMask(out) ? out.toUpperCase() : "";
        }catch(Exception ignored){
            return "";
        }
    }

    static boolean isValidHexMask(String s){
        if(s == null || s.isEmpty() || s.length() > 16) return false;
        for(int i = 0; i < s.length(); i++){
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if(!hex) return false;
        }
        return true;
    }
}
