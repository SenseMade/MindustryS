package mindustry.launcher;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;

/**
 * Pure-Java universal JAR patch creator and applier for MindustryS and community full forks.
 *
 * <p>A patch archive ({@code Mindustry-delta.zip} or {@code Mindustry-patch.zip}) contains:
 * <ul>
 *   <li>{@value #MANIFEST_ENTRY}: a deterministic sorted manifest of every file entry in the target JAR,
 *       recording each entry's uncompressed SHA-256 hash and byte length.</li>
 *   <li>Only the entries that are added or changed relative to the reference base JAR.</li>
 * </ul>
 *
 * <p>At update time, {@link #applyPatch} reuses untouched entries from any available local donor JARs
 * (existing cached {@code Mindustry.jar}, adjacent JAR, or Steam's vanilla {@code jre/desktop.jar}),
 * merges the new/changed entries from the patch archive, and cryptographically verifies every single
 * entry's uncompressed SHA-256 against the manifest before accepting the assembled JAR.
 */
public final class JarPatcher{
    public static final String MANIFEST_ENTRY = "META-INF/mindustrys-patch.manifest";
    public static final String PATCH_ASSET_NAME = "Mindustry-patch.zip";
    public static final String DELTA_ASSET_NAME = "Mindustry-delta.zip";
    public static final String PATCH_INFO_ASSET_NAME = "patch-info.properties";

    private static final long FIXED_ZIP_TIME = 1704067200000L; // 2024-01-01T00:00:00Z

    private JarPatcher(){
    }

    public interface ApplyProgressListener{
        void onEntryProgress(int completedEntries, int totalEntries);
    }

    public static final class ManifestEntry{
        public final String sha256;
        public final long size;
        public final String path;

        public ManifestEntry(String sha256, long size, String path){
            this.sha256 = sha256;
            this.size = size;
            this.path = path;
        }
    }

    public static final class PatchManifest{
        public final String tag;
        public final List<ManifestEntry> entries;

        public PatchManifest(String tag, List<ManifestEntry> entries){
            this.tag = tag == null ? "" : tag;
            this.entries = entries;
        }
    }

    public static final class PatchStats{
        public final int totalEntries;
        public final int patchedEntries;
        public final int reusedEntries;
        public final long patchBytes;

        public PatchStats(int totalEntries, int patchedEntries, int reusedEntries, long patchBytes){
            this.totalEntries = totalEntries;
            this.patchedEntries = patchedEntries;
            this.reusedEntries = reusedEntries;
            this.patchBytes = patchBytes;
        }
    }

    public static final class PatchInfo{
        public final String deltaAsset;
        public final String deltaFromTag;
        public final String patchAsset;
        public final String baseBuild;

        public PatchInfo(String deltaAsset, String deltaFromTag, String patchAsset, String baseBuild){
            this.deltaAsset = deltaAsset == null ? "" : deltaAsset.trim();
            this.deltaFromTag = deltaFromTag == null ? "" : deltaFromTag.trim();
            this.patchAsset = patchAsset == null ? "" : patchAsset.trim();
            this.baseBuild = baseBuild == null ? "" : baseBuild.trim();
        }

        public static PatchInfo parse(String text){
            Properties p = new Properties();
            if(text != null && !text.trim().isEmpty()){
                try{
                    p.load(new StringReader(text));
                }catch(IOException ignored){
                }
            }
            return new PatchInfo(
                p.getProperty("delta.asset", ""),
                p.getProperty("delta.fromTag", ""),
                p.getProperty("patch.asset", ""),
                p.getProperty("patch.baseBuild", "")
            );
        }

        public String format(){
            StringBuilder sb = new StringBuilder();
            sb.append("# MindustryS Patch Index\n");
            if(!patchAsset.isEmpty()) sb.append("patch.asset=").append(patchAsset).append('\n');
            if(!baseBuild.isEmpty()) sb.append("patch.baseBuild=").append(baseBuild).append('\n');
            if(!deltaAsset.isEmpty()) sb.append("delta.asset=").append(deltaAsset).append('\n');
            if(!deltaFromTag.isEmpty()) sb.append("delta.fromTag=").append(deltaFromTag).append('\n');
            return sb.toString();
        }
    }

    /**
     * Creates a patch archive ({@code outPatchZip}) containing the full target manifest plus every
     * entry in {@code targetJar} that is absent or differs in content SHA-256 from {@code baseJar}.
     */
    public static PatchStats createPatch(Path targetJar, Path baseJar, Path outPatchZip, String tag) throws IOException{
        if(targetJar == null || !Files.isRegularFile(targetJar)){
            throw new IOException("Target JAR not found: " + targetJar);
        }
        if(baseJar == null || !Files.isRegularFile(baseJar)){
            throw new IOException("Base JAR not found: " + baseJar);
        }

        Map<String, String> baseHashes = indexJarContentHashes(baseJar);
        Map<String, byte[]> targetEntries = new TreeMap<String, byte[]>();
        List<ManifestEntry> manifestEntries = new ArrayList<ManifestEntry>();

        try(ZipFile zf = new ZipFile(targetJar.toFile(), StandardCharsets.UTF_8)){
            Enumeration<? extends ZipEntry> en = zf.entries();
            List<ZipEntry> sorted = new ArrayList<ZipEntry>();
            while(en.hasMoreElements()){
                ZipEntry e = en.nextElement();
                if(!e.isDirectory() && !MANIFEST_ENTRY.equals(e.getName())){
                    sorted.add(e);
                }
            }
            Collections.sort(sorted, new Comparator<ZipEntry>(){
                @Override
                public int compare(ZipEntry a, ZipEntry b){
                    return a.getName().compareTo(b.getName());
                }
            });

            Set<String> seen = new HashSet<String>();
            for(ZipEntry e : sorted){
                String name = e.getName();
                if(!seen.add(name)) continue;
                byte[] data = readEntryBytes(zf, e);
                String hash = sha256Hex(data);
                manifestEntries.add(new ManifestEntry(hash, data.length, name));
                String baseHash = baseHashes.get(name);
                if(baseHash == null || !baseHash.equals(hash)){
                    targetEntries.put(name, data);
                }
            }
        }

        if(outPatchZip.getParent() != null){
            Files.createDirectories(outPatchZip.getParent());
        }

        String manifestText = formatManifest(tag, manifestEntries);
        byte[] manifestBytes = manifestText.getBytes(StandardCharsets.UTF_8);

        try(ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(outPatchZip)), StandardCharsets.UTF_8)){
            zos.setLevel(Deflater.BEST_COMPRESSION);
            writeZipEntry(zos, MANIFEST_ENTRY, manifestBytes, false);
            for(Map.Entry<String, byte[]> entry : targetEntries.entrySet()){
                String name = entry.getKey();
                byte[] data = entry.getValue();
                writeZipEntry(zos, name, data, isPreCompressedMedia(name));
            }
        }

        int total = manifestEntries.size();
        int patched = targetEntries.size();
        return new PatchStats(total, patched, total - patched, Files.size(outPatchZip));
    }

    /**
     * Assembles a verified target JAR at {@code outJar} by combining {@code patchZip} with one or more
     * local donor JARs (e.g. cached {@code Mindustry.jar}, Steam's {@code jre/desktop.jar}).
     *
     * <p>Throws {@link IOException} if any entry in the manifest cannot be satisfied with an exact
     * uncompressed SHA-256 match, guaranteeing that callers can safely fall back to another tier.
     */
    public static PatchStats applyPatch(
        Path patchZip,
        List<Path> donorJars,
        Path outJar,
        ApplyProgressListener listener
    ) throws IOException{
        if(patchZip == null || !Files.isRegularFile(patchZip)){
            throw new IOException("Patch archive not found: " + patchZip);
        }

        List<ZipFile> openedDonors = new ArrayList<ZipFile>();
        try(ZipFile patchZf = new ZipFile(patchZip.toFile(), StandardCharsets.UTF_8)){
            ZipEntry manifestZe = patchZf.getEntry(MANIFEST_ENTRY);
            if(manifestZe == null){
                throw new IOException("Invalid patch archive: missing " + MANIFEST_ENTRY);
            }
            PatchManifest manifest = parseManifest(new String(readEntryBytes(patchZf, manifestZe), StandardCharsets.UTF_8));
            if(manifest.entries.isEmpty()){
                throw new IOException("Invalid patch archive: empty manifest.");
            }

            if(donorJars != null){
                Set<Path> unique = new LinkedHashSet<Path>();
                for(Path p : donorJars){
                    if(p == null) continue;
                    Path norm = p.toAbsolutePath().normalize();
                    if(unique.add(norm) && Files.isRegularFile(norm)){
                        try{
                            openedDonors.add(new ZipFile(norm.toFile(), StandardCharsets.UTF_8));
                        }catch(IOException ignored){
                            // Corrupt donor JAR is skipped; other donors or fallback will handle it
                        }
                    }
                }
            }

            if(outJar.getParent() != null){
                Files.createDirectories(outJar.getParent());
            }

            int total = manifest.entries.size();
            int patchedCount = 0;
            int reusedCount = 0;
            int done = 0;

            try(ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(outJar), 65536), StandardCharsets.UTF_8)){
                zos.setLevel(Deflater.BEST_SPEED);

                // Write META-INF/MANIFEST.MF first when present (JAR spec convention)
                ManifestEntry jarManifestFirst = null;
                for(ManifestEntry me : manifest.entries){
                    if("META-INF/MANIFEST.MF".equals(me.path)){
                        jarManifestFirst = me;
                        break;
                    }
                }
                if(jarManifestFirst != null){
                    boolean fromPatch = copyVerifiedEntry(jarManifestFirst, patchZf, openedDonors, zos);
                    if(fromPatch) patchedCount++; else reusedCount++;
                    done++;
                    if(listener != null) listener.onEntryProgress(done, total);
                }

                for(ManifestEntry me : manifest.entries){
                    if(me == jarManifestFirst) continue;
                    boolean fromPatch = copyVerifiedEntry(me, patchZf, openedDonors, zos);
                    if(fromPatch) patchedCount++; else reusedCount++;
                    done++;
                    if(listener != null && (done == total || (done & 63) == 0)){
                        listener.onEntryProgress(done, total);
                    }
                }
            }

            return new PatchStats(total, patchedCount, reusedCount, Files.size(patchZip));
        }catch(IOException e){
            try{
                Files.deleteIfExists(outJar);
            }catch(IOException ignored){
            }
            throw e;
        }finally{
            for(ZipFile donor : openedDonors){
                try{
                    donor.close();
                }catch(IOException ignored){
                }
            }
        }
    }

    private static boolean copyVerifiedEntry(
        ManifestEntry expected,
        ZipFile patchZf,
        List<ZipFile> donors,
        ZipOutputStream zos
    ) throws IOException{
        ZipEntry patchEntry = patchZf.getEntry(expected.path);
        if(patchEntry != null && !patchEntry.isDirectory()){
            byte[] data = readEntryBytes(patchZf, patchEntry);
            if(data.length != expected.size || !expected.sha256.equalsIgnoreCase(sha256Hex(data))){
                throw new IOException("Patch entry checksum mismatch: " + expected.path);
            }
            writeZipEntry(zos, expected.path, data, isPreCompressedMedia(expected.path));
            return true;
        }

        for(ZipFile donor : donors){
            ZipEntry donorEntry = donor.getEntry(expected.path);
            if(donorEntry == null || donorEntry.isDirectory()) continue;
            if(donorEntry.getSize() >= 0 && donorEntry.getSize() != expected.size) continue;
            byte[] data = readEntryBytes(donor, donorEntry);
            if(data.length == expected.size && expected.sha256.equalsIgnoreCase(sha256Hex(data))){
                writeZipEntry(zos, expected.path, data, isPreCompressedMedia(expected.path));
                return false;
            }
        }

        throw new IOException("Missing or mismatched donor entry: " + expected.path);
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, byte[] data, boolean storeUncompressed) throws IOException{
        ZipEntry outEntry = new ZipEntry(name);
        outEntry.setTime(FIXED_ZIP_TIME);
        if(storeUncompressed){
            CRC32 crc = new CRC32();
            crc.update(data);
            outEntry.setMethod(ZipEntry.STORED);
            outEntry.setSize(data.length);
            outEntry.setCompressedSize(data.length);
            outEntry.setCrc(crc.getValue());
        }else{
            outEntry.setMethod(ZipEntry.DEFLATED);
        }
        zos.putNextEntry(outEntry);
        zos.write(data);
        zos.closeEntry();
    }

    static boolean isPreCompressedMedia(String name){
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".ogg")
            || lower.endsWith(".png")
            || lower.endsWith(".mp3")
            || lower.endsWith(".jpg")
            || lower.endsWith(".jpeg")
            || lower.endsWith(".webp")
            || lower.endsWith(".zip")
            || lower.endsWith(".gz");
    }

    private static Map<String, String> indexJarContentHashes(Path jarPath) throws IOException{
        Map<String, String> map = new HashMap<String, String>();
        try(ZipFile zf = new ZipFile(jarPath.toFile(), StandardCharsets.UTF_8)){
            Enumeration<? extends ZipEntry> en = zf.entries();
            while(en.hasMoreElements()){
                ZipEntry e = en.nextElement();
                if(e.isDirectory()) continue;
                byte[] data = readEntryBytes(zf, e);
                map.put(e.getName(), sha256Hex(data));
            }
        }
        return map;
    }

    static String formatManifest(String tag, List<ManifestEntry> entries){
        StringBuilder sb = new StringBuilder(entries.size() * 96 + 128);
        sb.append("# MindustryS Universal Patch Manifest v1\n");
        if(tag != null && !tag.trim().isEmpty()){
            sb.append("# tag=").append(tag.trim()).append('\n');
        }
        for(ManifestEntry e : entries){
            sb.append(e.sha256).append('\t').append(e.size).append('\t').append(e.path).append('\n');
        }
        return sb.toString();
    }

    static PatchManifest parseManifest(String text) throws IOException{
        String tag = "";
        List<ManifestEntry> list = new ArrayList<ManifestEntry>();
        String[] lines = text.split("\\r?\\n");
        for(String raw : lines){
            if(raw.isEmpty()) continue;
            if(raw.startsWith("#")){
                if(raw.startsWith("# tag=")){
                    tag = raw.substring("# tag=".length()).trim();
                }
                continue;
            }
            int t1 = raw.indexOf('\t');
            if(t1 <= 0) throw new IOException("Malformed patch manifest line: " + raw);
            int t2 = raw.indexOf('\t', t1 + 1);
            if(t2 <= t1 + 1) throw new IOException("Malformed patch manifest line: " + raw);
            String sha = raw.substring(0, t1).trim();
            long size;
            try{
                size = Long.parseLong(raw.substring(t1 + 1, t2).trim());
            }catch(NumberFormatException nfe){
                throw new IOException("Invalid size in patch manifest: " + raw);
            }
            String path = raw.substring(t2 + 1);
            if(sha.length() != 64 || path.isEmpty()){
                throw new IOException("Invalid entry in patch manifest: " + raw);
            }
            list.add(new ManifestEntry(sha, size, path));
        }
        return new PatchManifest(tag, list);
    }

    private static byte[] readEntryBytes(ZipFile zf, ZipEntry e) throws IOException{
        long sz = e.getSize();
        ByteArrayOutputStream baos = new ByteArrayOutputStream(sz > 0 && sz < 16 * 1024 * 1024 ? (int)sz : 8192);
        byte[] buf = new byte[16384];
        try(InputStream in = zf.getInputStream(e)){
            int n;
            while((n = in.read(buf)) >= 0){
                baos.write(buf, 0, n);
            }
        }
        return baos.toByteArray();
    }

    private static String sha256Hex(byte[] data){
        try{
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for(byte b : digest){
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        }catch(NoSuchAlgorithmException e){
            throw new IllegalStateException(e);
        }
    }

    /**
     * Standalone CLI for Gradle / release scripts and downstream modder forks:
     * <pre>
     *   java -cp MindustryS-Launcher.jar mindustry.launcher.JarPatcher create \
     *       --target Mindustry.jar --base vanilla-160.9.jar --out Mindustry-patch.zip --tag v0.6.4
     *   java -cp MindustryS-Launcher.jar mindustry.launcher.JarPatcher info \
     *       --out patch-info.properties --patch Mindustry-patch.zip --base-build 160.9 \
     *       [--delta Mindustry-delta.zip --delta-from v0.6.3]
     *   java -cp MindustryS-Launcher.jar mindustry.launcher.JarPatcher apply \
     *       --patch Mindustry-patch.zip --out assembled.jar --donor donor1.jar [--donor donor2.jar]
     * </pre>
     */
    public static void main(String[] args) throws Exception{
        if(args == null || args.length == 0){
            System.err.println("Usage: JarPatcher <create|apply|info> [options]");
            System.exit(2);
            return;
        }
        String cmd = args[0];
        if("create".equalsIgnoreCase(cmd)){
            Path target = null, base = null, out = null;
            String tag = "";
            for(int i = 1; i < args.length; i++){
                if("--target".equals(args[i]) && i + 1 < args.length) target = Paths.get(args[++i]);
                else if("--base".equals(args[i]) && i + 1 < args.length) base = Paths.get(args[++i]);
                else if("--out".equals(args[i]) && i + 1 < args.length) out = Paths.get(args[++i]);
                else if("--tag".equals(args[i]) && i + 1 < args.length) tag = args[++i];
            }
            PatchStats stats = createPatch(target, base, out, tag);
            System.out.println("Created patch " + out + ": " + stats.patchedEntries + "/" + stats.totalEntries
                + " changed entries (" + (stats.patchBytes / 1024L) + " KB, " + stats.reusedEntries + " reused from base)");
        }else if("apply".equalsIgnoreCase(cmd)){
            Path patch = null, out = null;
            List<Path> donors = new ArrayList<Path>();
            for(int i = 1; i < args.length; i++){
                if("--patch".equals(args[i]) && i + 1 < args.length) patch = Paths.get(args[++i]);
                else if("--out".equals(args[i]) && i + 1 < args.length) out = Paths.get(args[++i]);
                else if("--donor".equals(args[i]) && i + 1 < args.length) donors.add(Paths.get(args[++i]));
            }
            PatchStats stats = applyPatch(patch, donors, out, null);
            System.out.println("Applied patch -> " + out + ": " + stats.patchedEntries + " patched, " + stats.reusedEntries + " reused (" + stats.totalEntries + " total)");
        }else if("info".equalsIgnoreCase(cmd)){
            Path out = null;
            String patchAsset = "", deltaAsset = "", deltaFrom = "", baseBuild = "";
            for(int i = 1; i < args.length; i++){
                if("--out".equals(args[i]) && i + 1 < args.length) out = Paths.get(args[++i]);
                else if("--patch".equals(args[i]) && i + 1 < args.length) patchAsset = args[++i];
                else if("--delta".equals(args[i]) && i + 1 < args.length) deltaAsset = args[++i];
                else if("--delta-from".equals(args[i]) && i + 1 < args.length) deltaFrom = args[++i];
                else if("--base-build".equals(args[i]) && i + 1 < args.length) baseBuild = args[++i];
            }
            if(out == null) throw new IllegalArgumentException("--out is required");
            if(out.getParent() != null) Files.createDirectories(out.getParent());
            PatchInfo info = new PatchInfo(deltaAsset, deltaFrom, patchAsset, baseBuild);
            Files.write(out, info.format().getBytes(StandardCharsets.UTF_8));
            System.out.println("Wrote patch info -> " + out);
        }else{
            System.err.println("Unknown command: " + cmd);
            System.exit(2);
        }
    }
}
