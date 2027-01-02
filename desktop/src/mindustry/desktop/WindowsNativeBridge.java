package mindustry.desktop;

import arc.util.*;

import java.lang.invoke.*;
import java.lang.reflect.*;
import java.util.*;

/**
 * In-process Windows native utilities powered by Java 22+ Foreign Function &amp; Memory API
 * ({@code java.lang.foreign}) via reflection so this class compiles cleanly on Java 17 and
 * executes directly in-process on Java 22+ (including Steam's bundled Java 25) with zero
 * {@code powershell.exe}, {@code Add-Type}, or dropped helper scripts.
 */
public final class WindowsNativeBridge{
    private static final int RELATION_PROCESSOR_CORE = 0;
    private static final int DISPLAY_DEVICE_ATTACHED_TO_DESKTOP = 0x1;
    private static final int ENUM_CURRENT_SETTINGS = -1;
    private static final int DISPLAY_DEVICEW_SIZE = 840;
    private static final int DISPLAY_DEVICEW_OFF_NAME = 4;
    private static final int DISPLAY_DEVICEW_OFF_STATE = 324;
    private static final int DEVMODEW_SIZE = 220;
    private static final int DEVMODEW_OFF_SIZE = 68;
    private static final int DEVMODEW_OFF_FREQ = 184;

    private static volatile Boolean ffmAvailableCache;

    private WindowsNativeBridge(){
    }

    /** Returns {@code true} when running on a Java 22+ JVM that provides {@code java.lang.foreign}. */
    public static boolean isFfmAvailable(){
        Boolean cached = ffmAvailableCache;
        if(cached != null) return cached;
        boolean ok;
        try{
            Class.forName("java.lang.foreign.Linker");
            Class.forName("java.lang.foreign.Arena");
            ok = true;
        }catch(Throwable t){
            ok = false;
        }
        ffmAvailableCache = ok;
        return ok;
    }

    /**
     * Detects a hybrid Windows CPU's Performance-Core affinity mask directly via
     * {@code kernel32.dll!GetLogicalProcessorInformationEx}. Returns an uppercase hex mask
     * (e.g. {@code "FF"}) or {@code ""} when symmetric, multi-group (&gt;64 threads), or FFM unavailable.
     */
    public static String detectPCoreAffinityMask(){
        if(!OS.isWindows || !isFfmAvailable()) return "";
        try{
            FfmEnv env = FfmEnv.open();
            try{
                Object kernel32 = env.loadLibrary("kernel32.dll");
                MethodHandle fnGetInfo = env.find(kernel32, "GetLogicalProcessorInformationEx",
                    env.intLayout, env.intLayout, env.addrLayout, env.addrLayout);
                if(fnGetInfo == null) return "";

                Object lenBuf = env.allocate(4L, 4L);
                env.setInt(lenBuf, 0L, 0);
                fnGetInfo.invokeWithArguments(RELATION_PROCESSOR_CORE, env.nullSeg, lenBuf);
                int len = env.getInt(lenBuf, 0L);
                if(len <= 0 || len > 4 * 1024 * 1024) return "";

                Object buf = env.allocate(len, Math.max(8L, env.addrSize));
                env.setInt(lenBuf, 0L, len);
                int ok = (Integer)fnGetInfo.invokeWithArguments(RELATION_PROCESSOR_CORE, buf, lenBuf);
                if(ok == 0) return "";
                int actualLen = Math.min(len, Math.max(0, env.getInt(lenBuf, 0L)));
                byte[] bytes = env.copyBytes(buf, actualLen);
                return parsePCoreMaskFromBuffer(bytes, (int)env.addrSize);
            }finally{
                env.close();
            }
        }catch(Throwable ignored){
            return "";
        }
    }

    /**
     * Pure-Java parser for the Windows {@code SYSTEM_LOGICAL_PROCESSOR_INFORMATION_EX} buffer
     * returned by {@code GetLogicalProcessorInformationEx(RelationProcessorCore)}.
     */
    public static String parsePCoreMaskFromBuffer(byte[] buf, int ptrSize){
        if(buf == null || buf.length < 32 || (ptrSize != 4 && ptrSize != 8)) return "";
        int groupStride = ptrSize + 8; // KAFFINITY (ptrSize) + WORD Group (2) + WORD Reserved[3] (6)
        List<Integer> effList = new ArrayList<>();
        List<Long> maskList = new ArrayList<>();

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

    /**
     * Applies a Windows process affinity hex mask directly in-process via
     * {@code kernel32.dll!GetCurrentProcess} and {@code SetProcessAffinityMask}.
     */
    public static boolean applyProcessAffinityMask(String hexMask){
        if(!OS.isWindows || !isFfmAvailable() || hexMask == null) return false;
        String maskStr = hexMask.trim();
        if(!maskStr.matches("^[0-9A-Fa-f]{1,16}$")) return false;
        long mask;
        try{
            mask = Long.parseUnsignedLong(maskStr, 16);
        }catch(NumberFormatException e){
            return false;
        }
        if(mask == 0L) return false;

        try{
            FfmEnv env = FfmEnv.open();
            try{
                Object kernel32 = env.loadLibrary("kernel32.dll");
                MethodHandle fnGetCurrent = env.find(kernel32, "GetCurrentProcess", env.addrLayout);
                Object maskLayout = env.is64Bit ? env.longLayout : env.intLayout;
                MethodHandle fnSetAffinity = env.find(kernel32, "SetProcessAffinityMask",
                    env.intLayout, env.addrLayout, maskLayout);
                if(fnGetCurrent == null || fnSetAffinity == null) return false;

                Object procHandle = fnGetCurrent.invokeWithArguments();
                int res = env.is64Bit
                    ? (Integer)fnSetAffinity.invokeWithArguments(procHandle, mask)
                    : (Integer)fnSetAffinity.invokeWithArguments(procHandle, (int)mask);
                return res != 0;
            }finally{
                env.close();
            }
        }catch(Throwable ignored){
            return false;
        }
    }

    /**
     * Queries the highest active display refresh rate (Hz) across all attached Windows monitors via
     * {@code user32.dll!EnumDisplayDevicesW} and {@code EnumDisplaySettingsW}. Returns {@code 0} if unavailable.
     */
    public static int queryMaxDisplayRefreshRate(){
        if(!OS.isWindows || !isFfmAvailable()) return 0;
        try{
            FfmEnv env = FfmEnv.open();
            try{
                Object user32 = env.loadLibrary("user32.dll");
                MethodHandle fnEnumDevices = env.find(user32, "EnumDisplayDevicesW",
                    env.intLayout, env.addrLayout, env.intLayout, env.addrLayout, env.intLayout);
                MethodHandle fnEnumSettings = env.find(user32, "EnumDisplaySettingsW",
                    env.intLayout, env.addrLayout, env.intLayout, env.addrLayout);
                if(fnEnumSettings == null) return 0;

                Object devMode = env.allocate(DEVMODEW_SIZE, 4L);
                int maxHz = 0;

                if(fnEnumDevices != null){
                    Object dispDev = env.allocate(DISPLAY_DEVICEW_SIZE, 4L);
                    for(int i = 0; i < 32; i++){
                        env.fillZero(dispDev);
                        env.setInt(dispDev, 0L, DISPLAY_DEVICEW_SIZE);
                        int ok = (Integer)fnEnumDevices.invokeWithArguments(env.nullSeg, i, dispDev, 0);
                        if(ok == 0) break;
                        int stateFlags = env.getInt(dispDev, DISPLAY_DEVICEW_OFF_STATE);
                        if((stateFlags & DISPLAY_DEVICE_ATTACHED_TO_DESKTOP) == 0) continue;

                        Object nameSlice = env.slice(dispDev, DISPLAY_DEVICEW_OFF_NAME, 64L);
                        env.fillZero(devMode);
                        env.setShort(devMode, DEVMODEW_OFF_SIZE, (short)DEVMODEW_SIZE);
                        if((Integer)fnEnumSettings.invokeWithArguments(nameSlice, ENUM_CURRENT_SETTINGS, devMode) != 0){
                            int hz = env.getInt(devMode, DEVMODEW_OFF_FREQ);
                            if(hz >= 30 && hz <= 1000 && hz > maxHz){
                                maxHz = hz;
                            }
                        }
                    }
                }

                if(maxHz == 0){
                    env.fillZero(devMode);
                    env.setShort(devMode, DEVMODEW_OFF_SIZE, (short)DEVMODEW_SIZE);
                    if((Integer)fnEnumSettings.invokeWithArguments(env.nullSeg, ENUM_CURRENT_SETTINGS, devMode) != 0){
                        int hz = env.getInt(devMode, DEVMODEW_OFF_FREQ);
                        if(hz >= 30 && hz <= 1000) maxHz = hz;
                    }
                }
                return maxHz;
            }finally{
                env.close();
            }
        }catch(Throwable ignored){
            return 0;
        }
    }

    /**
     * Flashes the current process's Windows taskbar button orange until focused using
     * {@code user32.dll!FlashWindowEx} in-process via FFM. Safely no-ops on Java 17–21.
     */
    public static boolean flashTaskbar(long pid){
        if(!OS.isWindows || !isFfmAvailable()) return false;
        try{
            FfmEnv env = FfmEnv.open();
            try{
                Object user32 = env.loadLibrary("user32.dll");
                MethodHandle mhTop = env.find(user32, "GetTopWindow", env.addrLayout, env.addrLayout);
                MethodHandle mhGetWin = env.find(user32, "GetWindow", env.addrLayout, env.addrLayout, env.intLayout);
                MethodHandle mhGetPid = env.find(user32, "GetWindowThreadProcessId", env.intLayout, env.addrLayout, env.addrLayout);
                MethodHandle mhVis = env.find(user32, "IsWindowVisible", env.intLayout, env.addrLayout);
                MethodHandle mhForeground = env.find(user32, "GetForegroundWindow", env.addrLayout);
                MethodHandle mhFlash = env.find(user32, "FlashWindowEx", env.intLayout, env.addrLayout);
                if(mhTop == null || mhGetWin == null || mhGetPid == null || mhVis == null || mhFlash == null){
                    return false;
                }

                Object pidBuf = env.allocate(4L, 4L);
                Object targetHwnd = null;
                Object cur = mhTop.invokeWithArguments(env.nullSeg);
                int safety = 0;
                while(cur != null && env.address(cur) != 0L && safety++ < 4096){
                    int vis = (Integer)mhVis.invokeWithArguments(cur);
                    if(vis != 0){
                        Object owner = mhGetWin.invokeWithArguments(cur, 4); // GW_OWNER
                        if(owner == null || env.address(owner) == 0L){
                            env.setInt(pidBuf, 0L, 0);
                            mhGetPid.invokeWithArguments(cur, pidBuf);
                            int winPid = env.getInt(pidBuf, 0L);
                            if(Integer.toUnsignedLong(winPid) == pid){
                                targetHwnd = cur;
                                break;
                            }
                        }
                    }
                    cur = mhGetWin.invokeWithArguments(cur, 2); // GW_HWNDNEXT
                }

                if(targetHwnd == null) return false;

                if(mhForeground != null){
                    Object fg = mhForeground.invokeWithArguments();
                    if(fg != null && env.address(fg) == env.address(targetHwnd)){
                        return true; // already in foreground
                    }
                }

                // FLASHWINFO: 64-bit = 32 bytes (0:cbSize, 8:hwnd, 16:dwFlags, 20:uCount, 24:dwTimeout)
                //             32-bit = 20 bytes (0:cbSize, 4:hwnd, 8:dwFlags, 12:uCount, 16:dwTimeout)
                int structSize = env.is64Bit ? 32 : 20;
                long offHwnd = env.is64Bit ? 8L : 4L;
                long offFlags = env.is64Bit ? 16L : 8L;
                long offCount = env.is64Bit ? 20L : 12L;
                long offTimeout = env.is64Bit ? 24L : 16L;

                Object fwi = env.allocate(structSize, env.addrSize);
                env.setInt(fwi, 0L, structSize);
                env.setAddr(fwi, offHwnd, targetHwnd);
                env.setInt(fwi, offFlags, 15); // FLASHW_ALL (3) | FLASHW_TIMERNOFG (12)
                env.setInt(fwi, offCount, 0);
                env.setInt(fwi, offTimeout, 0);
                mhFlash.invokeWithArguments(fwi);
                return true;
            }finally{
                env.close();
            }
        }catch(Throwable ignored){
            return false;
        }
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

    private static final class FfmEnv implements AutoCloseable{
        final Class<?> arenaCls;
        final Class<?> layoutCls;
        final Object linker;
        final Object addrLayout;
        final Object intLayout;
        final Object shortLayout;
        final Object longLayout;
        final Object byteLayout;
        final Object nullSeg;
        final Object emptyOpts;
        final long addrSize;
        final boolean is64Bit;
        final AutoCloseable arena;

        final Method libraryLookup;
        final Method symbolFind;
        final Method descOf;
        final Method downcallHandle;
        final Method allocate;
        final Method segAddress;
        final Method segGetInt;
        final Method segSetInt;
        final Method segSetShort;
        final Method segSetAddr;
        final Method segGetByte;
        final Method segFill;
        final Method segAsSlice;

        private FfmEnv() throws Throwable{
            arenaCls = Class.forName("java.lang.foreign.Arena");
            Class<?> linkerCls = Class.forName("java.lang.foreign.Linker");
            Class<?> lookupCls = Class.forName("java.lang.foreign.SymbolLookup");
            Class<?> descCls = Class.forName("java.lang.foreign.FunctionDescriptor");
            layoutCls = Class.forName("java.lang.foreign.MemoryLayout");
            Class<?> valLayoutCls = Class.forName("java.lang.foreign.ValueLayout");
            Class<?> segCls = Class.forName("java.lang.foreign.MemorySegment");
            Class<?> optCls = Class.forName("java.lang.foreign.Linker$Option");
            Class<?> ofIntCls = Class.forName("java.lang.foreign.ValueLayout$OfInt");
            Class<?> ofShortCls = Class.forName("java.lang.foreign.ValueLayout$OfShort");
            Class<?> ofByteCls = Class.forName("java.lang.foreign.ValueLayout$OfByte");
            Class<?> addrLayoutCls = Class.forName("java.lang.foreign.AddressLayout");

            linker = linkerCls.getMethod("nativeLinker").invoke(null);
            addrLayout = valLayoutCls.getField("ADDRESS").get(null);
            intLayout = valLayoutCls.getField("JAVA_INT").get(null);
            shortLayout = valLayoutCls.getField("JAVA_SHORT").get(null);
            longLayout = valLayoutCls.getField("JAVA_LONG").get(null);
            byteLayout = valLayoutCls.getField("JAVA_BYTE").get(null);
            nullSeg = segCls.getField("NULL").get(null);
            addrSize = (Long)layoutCls.getMethod("byteSize").invoke(addrLayout);
            is64Bit = addrSize >= 8L;
            emptyOpts = Array.newInstance(optCls, 0);

            libraryLookup = lookupCls.getMethod("libraryLookup", String.class, arenaCls);
            symbolFind = lookupCls.getMethod("find", String.class);
            descOf = descCls.getMethod("of", layoutCls, Array.newInstance(layoutCls, 0).getClass());
            downcallHandle = linkerCls.getMethod("downcallHandle", segCls, descCls, Array.newInstance(optCls, 0).getClass());
            allocate = arenaCls.getMethod("allocate", long.class, long.class);
            segAddress = segCls.getMethod("address");
            segGetInt = segCls.getMethod("get", ofIntCls, long.class);
            segSetInt = segCls.getMethod("set", ofIntCls, long.class, int.class);
            segSetShort = segCls.getMethod("set", ofShortCls, long.class, short.class);
            segSetAddr = segCls.getMethod("set", addrLayoutCls, long.class, segCls);
            segGetByte = segCls.getMethod("get", ofByteCls, long.class);
            segFill = segCls.getMethod("fill", byte.class);
            segAsSlice = segCls.getMethod("asSlice", long.class, long.class);

            arena = (AutoCloseable)arenaCls.getMethod("ofConfined").invoke(null);
        }

        static FfmEnv open() throws Throwable{
            return new FfmEnv();
        }

        Object loadLibrary(String dllName) throws Throwable{
            return libraryLookup.invoke(null, dllName, arena);
        }

        @Nullable MethodHandle find(Object lookup, String name, Object retLayout, Object... argLayouts) throws Throwable{
            Optional<?> sym = (Optional<?>)symbolFind.invoke(lookup, name);
            if(sym == null || sym.isEmpty()) return null;
            Object argsArr = Array.newInstance(layoutCls, argLayouts.length);
            for(int i = 0; i < argLayouts.length; i++){
                Array.set(argsArr, i, argLayouts[i]);
            }
            Object desc = descOf.invoke(null, retLayout, argsArr);
            return (MethodHandle)downcallHandle.invoke(linker, sym.get(), desc, emptyOpts);
        }

        Object allocate(long byteSize, long align) throws Throwable{
            return allocate.invoke(arena, byteSize, align);
        }

        long address(Object seg) throws Throwable{
            return (Long)segAddress.invoke(seg);
        }

        int getInt(Object seg, long offset) throws Throwable{
            return (Integer)segGetInt.invoke(seg, intLayout, offset);
        }

        void setInt(Object seg, long offset, int val) throws Throwable{
            segSetInt.invoke(seg, intLayout, offset, val);
        }

        void setShort(Object seg, long offset, short val) throws Throwable{
            segSetShort.invoke(seg, shortLayout, offset, val);
        }

        void setAddr(Object seg, long offset, Object val) throws Throwable{
            segSetAddr.invoke(seg, addrLayout, offset, val);
        }

        void fillZero(Object seg) throws Throwable{
            segFill.invoke(seg, (byte)0);
        }

        Object slice(Object seg, long offset, long byteSize) throws Throwable{
            return segAsSlice.invoke(seg, offset, byteSize);
        }

        byte[] copyBytes(Object seg, int len) throws Throwable{
            byte[] out = new byte[len];
            for(int i = 0; i < len; i++){
                out[i] = (Byte)segGetByte.invoke(seg, byteLayout, (long)i);
            }
            return out;
        }

        @Override
        public void close() throws Exception{
            arena.close();
        }
    }
}
