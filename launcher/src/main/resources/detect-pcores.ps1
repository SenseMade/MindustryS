$ErrorActionPreference = 'Stop'

try {
    $src = @"
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;

public static class PCoreDetector {
    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GetLogicalProcessorInformationEx(
        int RelationshipType,
        IntPtr Buffer,
        ref int ReturnedLength
    );

    private static int PopCount(ulong v) {
        int count = 0;
        while (v != 0) {
            v &= v - 1;
            count++;
        }
        return count;
    }

    public static string DetectMaskHex() {
        int len = 0;
        GetLogicalProcessorInformationEx(0, IntPtr.Zero, ref len);
        if (len <= 0) return "";

        IntPtr buf = Marshal.AllocHGlobal(len);
        try {
            if (!GetLogicalProcessorInformationEx(0, buf, ref len)) return "";

            int ptrSize = IntPtr.Size;
            int groupStride = ptrSize + 8; // KAFFINITY (ptrSize) + WORD Group (2) + WORD Reserved[3] (6)
            var effList = new List<byte>();
            var maskList = new List<ulong>();
            var countList = new List<int>();

            int minEff = int.MaxValue;
            int maxEff = int.MinValue;
            int totalGroup0Threads = 0;
            bool hasOtherGroup = false;

            int offset = 0;
            while (offset + 32 <= len) {
                IntPtr rec = IntPtr.Add(buf, offset);
                int rel = Marshal.ReadInt32(rec, 0);
                int size = Marshal.ReadInt32(rec, 4);
                if (size <= 0 || offset + size > len) break;

                if (rel == 0) {
                    byte eff = Marshal.ReadByte(rec, 9);
                    ushort groupCount = (ushort)Marshal.ReadInt16(rec, 30);

                    ulong group0Mask = 0;
                    for (int g = 0; g < groupCount; g++) {
                        int gOff = 32 + g * groupStride;
                        if (gOff + groupStride > size) break;
                        ulong gMask = ptrSize == 8
                            ? (ulong)Marshal.ReadInt64(rec, gOff)
                            : (ulong)(uint)Marshal.ReadInt32(rec, gOff);
                        ushort group = (ushort)Marshal.ReadInt16(rec, gOff + ptrSize);
                        if (group == 0) {
                            group0Mask |= gMask;
                        } else if (gMask != 0) {
                            hasOtherGroup = true;
                        }
                    }

                    int threads = PopCount(group0Mask);
                    if (threads > 0) {
                        effList.Add(eff);
                        maskList.Add(group0Mask);
                        countList.Add(threads);
                        totalGroup0Threads += threads;
                        if (eff < minEff) minEff = eff;
                        if (eff > maxEff) maxEff = eff;
                    }
                }

                offset += size;
            }

            // Bail out on >64-thread multi-group CPUs or homogeneous CPUs
            if (hasOtherGroup || effList.Count == 0 || maxEff <= minEff) return "";

            ulong pMask = 0;
            int pThreads = 0;
            for (int i = 0; i < effList.Count; i++) {
                if (effList[i] == maxEff) {
                    pMask |= maskList[i];
                    pThreads += countList[i];
                }
            }

            // Support 4+ P-thread hybrid CPUs (e.g. Core Ultra 5 245K 6P/6T, Core Ultra 5 125H/225H 4P, i5-1235U 2P/4T)
            if (pThreads >= 4 && pThreads < totalGroup0Threads && pMask != 0) {
                return pMask.ToString("X");
            }
            return "";
        } finally {
            Marshal.FreeHGlobal(buf);
        }
    }
}
"@

    Add-Type -TypeDefinition $src -Language CSharp
    $mask = [PCoreDetector]::DetectMaskHex()
    if (-not [string]::IsNullOrWhiteSpace($mask)) {
        [Console]::Out.WriteLine($mask)
    }
} catch {
    # Ignore and fall back to unconstrained default affinity
}
