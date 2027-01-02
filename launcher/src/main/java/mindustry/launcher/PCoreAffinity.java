package mindustry.launcher;

import java.io.*;
import java.lang.invoke.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;

/**
 * Resolves and caches Windows hybrid CPU Performance-Core affinity masks once per CPU model
 * using pure in-process Java 22+ FFM ({@code kernel32.dll!GetLogicalProcessorInformationEx})
 * with zero {@code powershell.exe}, {@code Add-Type}, or dropped script files.
 */
public final class PCoreAffinity{
    private static final int RELATION_PROCESSOR_CORE = 0;
    private static volatile Boolean ffmSupportedCache;

    private PCoreAffinity(){
    }

    /** Returns {@code true} if the current JVM provides Java 22+ {@code java.lang.foreign}. */
    public static boolean isFfmSupported(){
        Boolean cached = ffmSupportedCache;
        if(cached != null) return cached;
        boolean ok;
        try{
            Class.forName("java.lang.foreign.Linker");
            Class.forName("java.lang.foreign.Arena");
            ok = true;
        }catch(Throwable t){
            ok = false;
        }
        ffmSupportedCache = ok;
        return ok;
    }

    public static String currentCpuKey(){
        String id = System.getenv("PROCESSOR_IDENTIFIER");
        String procs = System.getenv("NUMBER_OF_PROCESSORS");
        if(id == null) id = System.getProperty("os.arch", "unknown");
        if(procs == null) procs = Integer.toString(Runtime.getRuntime().availableProcessors());
        return id + ":" + procs;
    }

    /**
     * Resolves the cached or in-process detected P-core affinity mask.
     * When running on Java 8–21 (no FFM in launcher), returns {@code ""} without caching an
     * inaccurate empty result so the game's Java 22+/25 JVM (or a future Java 22+ launcher run)
     * can still detect P-cores cleanly.
     */
    public static String resolveMask(LauncherConfig config, Path dataDir, Path configFile){
        if(config == null || !config.preferPCores || !SteamLocator.isWindows()){
            return "";
        }

        String cpuKey = currentCpuKey();
        if(cpuKey.equals(config.cachedCpuId) && config.cachedPCoreMask != null){
            return config.cachedPCoreMask;
        }

        if(!isFfmSupported()){
            return "";
        }

        String detected = detectMaskInProcess();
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

    /**
     * Resolves the value to pass to {@code -Dmindustry.multicore.affinity=...} for the target game JVM.
     * Returns a hex mask when already detected, {@code "auto"} when the target game JVM is Java 22+
     * (e.g. Steam's Java 25) and the launcher itself could not probe FFM, or {@code ""} when disabled
     * or when the target game JVM is Java 17–21 (no FFM).
     */
    public static String resolveLaunchAffinityArg(LauncherConfig config, Path dataDir, Path configFile, int targetJavaMajor){
        if(config == null || !config.preferPCores || !SteamLocator.isWindows()){
            return "";
        }
        if(targetJavaMajor > 0 && targetJavaMajor < 22){
            return "";
        }
        String mask = resolveMask(config, dataDir, configFile);
        if(mask != null && !mask.isEmpty()){
            return mask;
        }
        // If launcher lacked FFM (e.g. Java 8-21) and never cached a result for this CPU,
        // delegate in-process detection directly to the target Java 22+/25 game JVM.
        String cpuKey = currentCpuKey();
        boolean alreadyCachedSymmetric = cpuKey.equals(config.cachedCpuId) && config.cachedPCoreMask != null;
        if(!alreadyCachedSymmetric && !isFfmSupported() && targetJavaMajor >= 22){
            return "auto";
        }
        return "";
    }

    static String detectMaskInProcess(){
        if(!SteamLocator.isWindows() || !isFfmSupported()) return "";
        try{
            Class<?> arenaCls = Class.forName("java.lang.foreign.Arena");
            Class<?> linkerCls = Class.forName("java.lang.foreign.Linker");
            Class<?> lookupCls = Class.forName("java.lang.foreign.SymbolLookup");
            Class<?> descCls = Class.forName("java.lang.foreign.FunctionDescriptor");
            Class<?> layoutCls = Class.forName("java.lang.foreign.MemoryLayout");
            Class<?> valLayoutCls = Class.forName("java.lang.foreign.ValueLayout");
            Class<?> segCls = Class.forName("java.lang.foreign.MemorySegment");
            Class<?> optCls = Class.forName("java.lang.foreign.Linker$Option");
            Class<?> ofIntCls = Class.forName("java.lang.foreign.ValueLayout$OfInt");
            Class<?> ofByteCls = Class.forName("java.lang.foreign.ValueLayout$OfByte");

            Object linker = linkerCls.getMethod("nativeLinker").invoke(null);
            Object addrLayout = valLayoutCls.getField("ADDRESS").get(null);
            Object intLayout = valLayoutCls.getField("JAVA_INT").get(null);
            Object byteLayout = valLayoutCls.getField("JAVA_BYTE").get(null);
            Object nullSeg = segCls.getField("NULL").get(null);
            long addrSize = (Long)layoutCls.getMethod("byteSize").invoke(addrLayout);

            Method descOf = descCls.getMethod("of", layoutCls, Array.newInstance(layoutCls, 0).getClass());
            Method downcall = linkerCls.getMethod("downcallHandle", segCls, descCls, Array.newInstance(optCls, 0).getClass());
            Object emptyOpts = Array.newInstance(optCls, 0);

            AutoCloseable arena = (AutoCloseable)arenaCls.getMethod("ofConfined").invoke(null);
            try{
                Object kernel32 = lookupCls.getMethod("libraryLookup", String.class, arenaCls).invoke(null, "kernel32.dll", arena);
                Optional<?> sym = (Optional<?>)lookupCls.getMethod("find", String.class).invoke(kernel32, "GetLogicalProcessorInformationEx");
                if(sym == null || !sym.isPresent()) return "";

                Object argLayouts = Array.newInstance(layoutCls, 3);
                Array.set(argLayouts, 0, intLayout);
                Array.set(argLayouts, 1, addrLayout);
                Array.set(argLayouts, 2, addrLayout);
                Object desc = descOf.invoke(null, intLayout, argLayouts);
                MethodHandle fnGetInfo = (MethodHandle)downcall.invoke(linker, sym.get(), desc, emptyOpts);

                Method allocate = arenaCls.getMethod("allocate", long.class, long.class);
                Method segGetInt = segCls.getMethod("get", ofIntCls, long.class);
                Method segSetInt = segCls.getMethod("set", ofIntCls, long.class, int.class);
                Method segGetByte = segCls.getMethod("get", ofByteCls, long.class);

                Object lenBuf = allocate.invoke(arena, 4L, 4L);
                segSetInt.invoke(lenBuf, intLayout, 0L, 0);
                fnGetInfo.invokeWithArguments(RELATION_PROCESSOR_CORE, nullSeg, lenBuf);
                int len = (Integer)segGetInt.invoke(lenBuf, intLayout, 0L);
                if(len <= 0 || len > 4 * 1024 * 1024) return "";

                Object buf = allocate.invoke(arena, (long)len, Math.max(8L, addrSize));
                segSetInt.invoke(lenBuf, intLayout, 0L, len);
                int ok = (Integer)fnGetInfo.invokeWithArguments(RELATION_PROCESSOR_CORE, buf, lenBuf);
                if(ok == 0) return "";
                int actualLen = Math.min(len, Math.max(0, (Integer)segGetInt.invoke(lenBuf, intLayout, 0L)));
                byte[] bytes = new byte[actualLen];
                for(int i = 0; i < actualLen; i++){
                    bytes[i] = (Byte)segGetByte.invoke(buf, byteLayout, (long)i);
                }
                return parsePCoreMaskFromBuffer(bytes, (int)addrSize);
            }finally{
                arena.close();
            }
        }catch(Throwable ignored){
            return "";
        }
    }

    /**
     * Pure-Java parser for Windows {@code SYSTEM_LOGICAL_PROCESSOR_INFORMATION_EX} buffers.
     */
    static String parsePCoreMaskFromBuffer(byte[] buf, int ptrSize){
        if(buf == null || buf.length < 32 || (ptrSize != 4 && ptrSize != 8)) return "";
        int groupStride = ptrSize + 8;
        List<Integer> effList = new ArrayList<Integer>();
        List<Long> maskList = new ArrayList<Long>();

        int minEff = Integer.MAX_VALUE;
        int maxEff = Integer.MIN_VALUE;
        int totalGroup0Threads = 0;
        boolean hasOtherGroup = false;

        int offset = 0;
        while(offset + 32 <= buf.length){
            int rel = readIntLE(buf, offset);
            int size = readIntLE(buf, offset + 4);
            if(size <= 0 || offset + size > buf.length) break;

            if(rel == RELATION_PROCESSOR_CORE){
                int eff = buf[offset + 9] & 0xFF;
                int groupCount = readShortLE(buf, offset + 30) & 0xFFFF;

                long group0Mask = 0L;
                for(int g = 0; g < groupCount; g++){
                    int gOff = offset + 32 + g * groupStride;
                    if(gOff + groupStride > offset + size) break;
                    long gMask = ptrSize == 8
                        ? readLongLE(buf, gOff)
                        : (readIntLE(buf, gOff) & 0xFFFFFFFFL);
                    int group = readShortLE(buf, gOff + ptrSize) & 0xFFFF;
                    if(group == 0){
                        group0Mask |= gMask;
                    }else if(gMask != 0L){
                        hasOtherGroup = true;
                    }
                }

                int threads = Long.bitCount(group0Mask);
                if(threads > 0){
                    effList.add(eff);
                    maskList.add(group0Mask);
                    totalGroup0Threads += threads;
                    if(eff < minEff) minEff = eff;
                    if(eff > maxEff) maxEff = eff;
                }
            }
            offset += size;
        }

        if(hasOtherGroup || effList.isEmpty() || maxEff <= minEff) return "";

        long pMask = 0L;
        int pThreads = 0;
        for(int i = 0; i < effList.size(); i++){
            if(effList.get(i) == maxEff){
                long m = maskList.get(i);
                pMask |= m;
                pThreads += Long.bitCount(m);
            }
        }

        if(pThreads >= 4 && pThreads < totalGroup0Threads && pMask != 0L){
            return Long.toHexString(pMask).toUpperCase(Locale.ROOT);
        }
        return "";
    }

    private static int readShortLE(byte[] b, int off){
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int readIntLE(byte[] b, int off){
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    private static long readLongLE(byte[] b, int off){
        return (readIntLE(b, off) & 0xFFFFFFFFL)
            | ((readIntLE(b, off + 4) & 0xFFFFFFFFL) << 32);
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
