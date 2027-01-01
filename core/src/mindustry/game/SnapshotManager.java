package mindustry.game;

import arc.*;
import arc.assets.*;
import arc.assets.loaders.*;
import arc.files.*;
import arc.graphics.*;
import arc.graphics.Texture.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import arc.util.io.*;
import mindustry.*;
import mindustry.core.GameState.*;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.game.Saves.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.io.*;
import mindustry.io.SaveIO.*;
import mindustry.net.*;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.*;

import static mindustry.Vars.*;

/**
 * Manages non-blocking periodic and manual rewind snapshots stored separately from saves/.
 */
public class SnapshotManager{
    public static final int DENSE_RECENT_COUNT = 5;

    public static class SnapshotEntry{
        public final String id;
        public final String group;
        public Fi file;
        public final Fi previewFile;
        public final long timestampMillis;
        public final long playtimeMs;
        public final int wave;
        public final boolean manual;
        public final boolean isSector;
        public final String mapName;
        public boolean pinned;
        public volatile boolean previewReady;
        boolean requestedPreview;

        public SnapshotEntry(
            String id,
            String group,
            Fi file,
            Fi previewFile,
            long timestampMillis,
            long playtimeMs,
            int wave,
            boolean manual,
            boolean isSector,
            String mapName,
            boolean pinned
        ){
            this.id = id;
            this.group = group;
            this.file = file;
            this.previewFile = previewFile;
            this.timestampMillis = timestampMillis;
            this.playtimeMs = playtimeMs;
            this.wave = wave;
            this.manual = manual;
            this.isSector = isSector;
            this.mapName = mapName == null ? "" : mapName;
            this.pinned = pinned;
            this.previewReady = previewFile != null && previewFile.exists() && previewFile.length() > 0L;
        }

        public Fi previewFile(){
            return previewFile;
        }

        public Fi loadPreviewFile(){
            return previewFile.sibling(previewFile.name() + ".spreview");
        }

        private @Nullable String cachedLoadPath;
        private @Nullable Texture cachedPreview;
        private long lastMissingCheckMs = 0L;

        public @Nullable Texture previewTexture(){
            if(cachedPreview != null){
                if(!cachedPreview.isDisposed()){
                    return cachedPreview;
                }
                cachedPreview = null;
            }
            if(!previewReady || Core.assets == null || previewFile == null){
                return null;
            }
            if(cachedLoadPath == null){
                cachedLoadPath = loadPreviewFile().path();
            }
            if(Core.assets.isLoaded(cachedLoadPath)){
                cachedPreview = Core.assets.get(cachedLoadPath);
                return cachedPreview;
            }
            if(!requestedPreview){
                long now = Time.millis();
                if(lastMissingCheckMs == 0L || now - lastMissingCheckMs >= 500L){
                    lastMissingCheckMs = now;
                    if(previewFile.exists() && previewFile.length() > 0L){
                        TextureLoader.TextureParameter param = new TextureLoader.TextureParameter();
                        param.genMipMaps = true;
                        param.minFilter = TextureFilter.mipMapLinearLinear;
                        param.magFilter = TextureFilter.nearest;
                        Core.assets.load(new AssetDescriptor<>(loadPreviewFile(), Texture.class, param));
                        requestedPreview = true;
                    }
                }
            }
            return null;
        }

        public void unloadPreview(){
            requestedPreview = false;
            cachedPreview = null;
            lastMissingCheckMs = 0L;
            if(Core.assets != null && previewFile != null){
                String loadPath = cachedLoadPath != null ? cachedLoadPath : loadPreviewFile().path();
                if(Core.assets.isLoaded(loadPath)){
                    Core.assets.unload(loadPath);
                }
            }
        }
    }

    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Snapshot-Writer");
        t.setDaemon(true);
        return t;
    });
    private final AtomicInteger inFlightWrites = new AtomicInteger(0);
    private final Object writeLock = new Object();

    private final Seq<SnapshotEntry> entries = new Seq<>();
    private @Nullable String activeGroup;
    private boolean activeGroupIsSandbox = false;
    private long nextSeq = 1L;
    private long sandboxSessionCounter = 1L;

    private float autoTimerSec = 0f;
    private double sessionPlaytimeSec = 0.0;
    private boolean rewindingNow = false;
    private static volatile boolean rewindingActive = false;
    private volatile boolean disposed = false;
    private int version = 1;

    private @Nullable String pendingTruncateGroup;
    private long pendingTruncateAfterTimestamp = 0L;
    private @Nullable String pendingTruncateAfterId;

    private @Nullable String currentAnchorGroup;
    private long currentAnchorTimestamp = 0L;
    private @Nullable String currentAnchorId;

    public SnapshotManager(){
        sweepOrphanedSandboxGroups();
        submitWrite(() -> pruneExpiredOnDisk(snapshotDirectory, Time.millis(), ForkQoL.snapshotRetentionDays));

        Events.on(WorldLoadEvent.class, e -> {
            if(disposed || rewindingNow) return;
            if(state != null && !state.isMenu()){
                bindCurrentGame(false);
            }
        });

        Events.on(StateChangeEvent.class, e -> {
            if(disposed || rewindingNow) return;
            if(e.to == State.menu){
                onExitToMenu();
            }else if(e.from == State.menu && (e.to == State.playing || e.to == State.paused)){
                bindCurrentGame(true);
            }
        });

        Events.run(Trigger.newGame, () -> {
            if(disposed || rewindingNow || state == null || !state.isGame()) return;
            if(activeGroup == null || !resolveGroupKey().equals(activeGroup) || activeGroupIsSandbox != isSandboxMode()){
                bindCurrentGame(false);
            }
        });
    }

    public int version(){
        return version;
    }

    public Seq<SnapshotEntry> getEntries(){
        return entries;
    }

    public @Nullable String getActiveGroup(){
        return activeGroup;
    }

    public boolean canTakeSnapshot(){
        return ForkQoL.autoSnapshots
            && state != null
            && state.isGame()
            && !state.isEditor()
            && !state.gameOver
            && (net == null || !net.client())
            && !Vars.disableSave;
    }

    public float secondsUntilNextAuto(){
        float intervalSec = Math.max(1, ForkQoL.snapshotIntervalMin) * 60f;
        return Math.max(0f, intervalSec - autoTimerSec);
    }

    public float getAutoProgress(){
        float intervalSec = Math.max(1, ForkQoL.snapshotIntervalMin) * 60f;
        return Mathf.clamp(autoTimerSec / intervalSec, 0f, 1f);
    }

    public long getCurrentPlaytimeMs(){
        return resolveCurrentPlaytimeMs();
    }

    public @Nullable SnapshotEntry getCurrentAnchorEntry(){
        if(activeGroup == null || !activeGroup.equals(currentAnchorGroup) || currentAnchorId == null){
            return null;
        }
        for(int i = 0; i < entries.size; i++){
            SnapshotEntry e = entries.get(i);
            if(currentAnchorId.equals(e.id)){
                return e;
            }
        }
        return null;
    }

    public int getCurrentInsertionIndex(){
        if(activeGroup == null || !activeGroup.equals(currentAnchorGroup) || currentAnchorId == null){
            return entries.size;
        }
        int insertAt = 0;
        for(int i = 0; i < entries.size; i++){
            if(compareEntryOrder(entries.get(i), currentAnchorTimestamp, currentAnchorId) <= 0){
                insertAt = i + 1;
            }else{
                break;
            }
        }
        return insertAt;
    }

    public boolean isPendingReplace(SnapshotEntry entry){
        if(entry == null || entry.pinned || activeGroup == null || !activeGroup.equals(pendingTruncateGroup) || pendingTruncateAfterId == null){
            return false;
        }
        return compareEntryOrder(entry, pendingTruncateAfterTimestamp, pendingTruncateAfterId) > 0;
    }

    public static boolean isRewinding(){
        return rewindingActive;
    }

    public static String formatPlaytimeDelta(long currentPlaytimeMs, long entryPlaytimeMs){
        if(currentPlaytimeMs >= entryPlaytimeMs){
            return SidebarAlerts.formatAgo(currentPlaytimeMs - entryPlaytimeMs);
        }
        long aheadSec = Math.max(1L, (entryPlaytimeMs - currentPlaytimeMs) / 1000L);
        if(aheadSec < 60L) return "+" + aheadSec + "s";
        long aheadMin = aheadSec / 60L;
        if(aheadMin < 60L) return "+" + aheadMin + "m";
        long aheadHr = aheadMin / 60L;
        return "+" + aheadHr + "h";
    }

    public void update(){
        if(activeGroup == null && canTakeSnapshot()){
            bindCurrentGame(false);
        }
        if(!canTakeSnapshot() || state == null || state.isPaused() || !state.isPlaying()){
            return;
        }
        if(Core.scene != null && Core.scene.hasDialog()){
            return;
        }
        float dt = Time.delta / 60f;
        if(dt <= 0f || dt > 1f){
            dt = Math.min(Math.max(dt, 0f), 1f);
        }
        sessionPlaytimeSec += dt;
        autoTimerSec += dt;
        float intervalSec = Math.max(1, ForkQoL.snapshotIntervalMin) * 60f;
        if(autoTimerSec >= intervalSec){
            takeSnapshot(false);
        }
    }

    public boolean takeSnapshot(boolean manual){
        if(!canTakeSnapshot() || snapshotDirectory == null) return false;
        if(logic != null) logic.flushTimeSlicing();
        if(activeGroup == null){
            bindCurrentGame(false);
        }
        if(activeGroup == null) return false;

        final String group = activeGroup;
        final long nowMs = Time.millis();
        final String id = nowMs + "_" + (nextSeq++);
        final long playtimeMs = resolveCurrentPlaytimeMs();
        final int wave = state.wave;
        final boolean isSector = state.isCampaign() && state.getSector() != null;
        final String mapName = state.map != null ? state.map.name() : "";

        Fi groupDir = snapshotDirectory.child(group);
        Fi targetFile = groupDir.child(id + "." + saveExtension);
        Fi previewFile = groupDir.child(id + ".png");

        byte[] rawBytes;
        try{
            ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
            SaveOptions opts = new SaveOptions();
            opts.skipCampaignFlush = true;
            opts.extraTags = StringMap.of(
                "snapshotGroup", group,
                "snapshotTrigger", manual ? "manual" : "auto",
                "snapshotPlaytime", String.valueOf(playtimeMs),
                "snapshotId", id
            );
            SaveIO.write(baos, opts);
            rawBytes = baos.toByteArray();
        }catch(Throwable t){
            Log.err("Failed to capture snapshot", t);
            return false;
        }

        Pixmap pixCopy = null;
        if(!headless && renderer != null && renderer.minimap != null){
            try{
                pixCopy = renderer.minimap.createThumbnailPixmap(MinimapSpriteRenderer.THUMBNAIL_MAX_DIM);
            }catch(Throwable t){
                Log.err(t);
            }
        }
        if(pixCopy == null && !headless && world != null && world.tiles != null && world.width() > 0 && world.height() > 0){
            try{
                pixCopy = MinimapSpriteRenderer.renderTilesThumbnail(world.tiles, MinimapSpriteRenderer.THUMBNAIL_MAX_DIM, state != null && state.isGame());
            }catch(Throwable t){
                Log.err(t);
            }
        }

        autoTimerSec = 0f;
        currentAnchorGroup = null;
        currentAnchorId = null;
        currentAnchorTimestamp = 0L;

        final Seq<Fi> filesToDelete = new Seq<>();
        if(group.equals(pendingTruncateGroup) && pendingTruncateAfterId != null){
            for(int i = entries.size - 1; i >= 0; i--){
                SnapshotEntry existing = entries.get(i);
                if(!existing.pinned && compareEntryOrder(existing, pendingTruncateAfterTimestamp, pendingTruncateAfterId) > 0){
                    entries.remove(i);
                    existing.unloadPreview();
                    filesToDelete.add(existing.file);
                    filesToDelete.add(existing.previewFile);
                }
            }
            pendingTruncateGroup = null;
            pendingTruncateAfterId = null;
            pendingTruncateAfterTimestamp = 0L;
        }

        SnapshotEntry entry = new SnapshotEntry(
            id,
            group,
            targetFile,
            previewFile,
            nowMs,
            playtimeMs,
            wave,
            manual,
            isSector,
            mapName,
            false
        );
        entry.previewReady = false;
        entries.add(entry);
        entries.sort(SnapshotManager::compareEntries);

        long baseIntervalMs = Math.max(1, ForkQoL.snapshotIntervalMin) * 60_000L;
        Seq<SnapshotEntry> victims = selectPruneVictims(entries, Math.max(5, ForkQoL.snapshotMaxCount), baseIntervalMs);
        for(SnapshotEntry v : victims){
            entries.remove(v, true);
            v.unloadPreview();
            filesToDelete.add(v.file);
            filesToDelete.add(v.previewFile);
        }

        version++;

        final Pixmap finalPix = pixCopy;
        submitWrite(() -> {
            Fi previewTmp = groupDir.child(id + ".png.tmp");
            try{
                groupDir.mkdirs();
                for(Fi del : filesToDelete){
                    deleteQuiet(del);
                }
                Fi tmp = groupDir.child(id + ".msav.tmp");
                Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
                try(DeflaterOutputStream out = new DeflaterOutputStream(tmp.write(false, bufferSize), deflater)){
                    out.write(rawBytes);
                }finally{
                    deflater.end();
                }
                tmp.moveTo(targetFile);
                if(finalPix != null){
                    previewTmp.writePng(finalPix);
                    previewTmp.moveTo(previewFile);
                    entry.previewReady = true;
                }
            }catch(Throwable t){
                Log.err("Failed to write snapshot " + id, t);
            }finally{
                deleteQuiet(previewTmp);
                if(finalPix != null){
                    finalPix.dispose();
                }
                if(Core.app != null){
                    Core.app.post(() -> version++);
                }else{
                    version++;
                }
            }
        });

        return true;
    }

    public void togglePin(SnapshotEntry entry){
        if(entry == null) return;
        boolean newPinned = !entry.pinned;
        Fi oldFile = entry.file;
        Fi newFile = oldFile.sibling(entry.id + (newPinned ? ".pin." : ".") + saveExtension);
        entry.pinned = newPinned;
        entry.file = newFile;
        version++;

        submitWrite(() -> {
            try{
                if(oldFile.exists() && !oldFile.equals(newFile)){
                    oldFile.moveTo(newFile);
                }
            }catch(Throwable t){
                Log.err("Failed to rename pinned snapshot", t);
            }
        });
    }

    public void deleteSnapshot(SnapshotEntry entry){
        if(entry == null) return;
        entries.remove(entry, true);
        entry.unloadPreview();
        version++;

        Fi f = entry.file;
        Fi p = entry.previewFile;
        submitWrite(() -> {
            deleteQuiet(f);
            deleteQuiet(p);
        });
    }

    public @Nullable SaveSlot promoteToSaveSlot(SnapshotEntry entry, String name) throws IOException{
        if(entry == null || control == null || control.saves == null) return null;
        awaitPendingWrites();
        if(!entry.file.exists()){
            throw new FileNotFoundException("Snapshot file missing: " + entry.file.path());
        }
        String cleanName = (name == null || name.trim().isEmpty()) ? ("Snapshot W" + entry.wave) : name.trim();
        return control.saves.addCustomSaveFromFile(entry.file, entry.previewFile, cleanName, entry.isSector);
    }

    public void rewind(SnapshotEntry entry){
        if(entry == null) return;
        awaitPendingWrites();
        if(!entry.file.exists()){
            if(ui != null) ui.showErrorMessage("@save.corrupted");
            return;
        }

        Runnable doLoad = () -> {
            if(ui != null){
                if(ui.paused != null) ui.paused.hide();
                if(ui.snapshots != null) ui.snapshots.hide();
                if(ui.restart != null) ui.restart.hide();
            }

            rewindingNow = true;
            rewindingActive = true;
            try{
                boolean wasServer = net != null && net.server();
                SaveSlot prevSlot = control != null && control.saves != null ? control.saves.getCurrent() : null;

                WorldReloader reloader = null;
                if(wasServer){
                    reloader = new WorldReloader();
                    reloader.begin();
                }else if(net != null && net.active()){
                    net.reset();
                }

                SaveIO.load(entry.file);

                state.gameOver = false;
                state.afterGameOver = false;
                state.won = false;
                state.rules.editor = false;

                if(control != null && control.saves != null){
                    if(state.isCampaign() && state.getSector() != null){
                        control.saves.setTotalPlaytime(entry.playtimeMs);
                        control.saves.saveSector(state.getSector());
                        Events.fire(new RulesLoadEvent(state.rules, true));
                    }else if(prevSlot != null && !prevSlot.isSector() && entry.group.equals("slot-" + prevSlot.file.nameWithoutExtension())){
                        control.saves.setCurrent(prevSlot);
                        control.saves.setTotalPlaytime(entry.playtimeMs);
                    }else{
                        control.saves.resetSave();
                        control.saves.setTotalPlaytime(entry.playtimeMs);
                    }
                }

                state.set(State.playing);

                if(wasServer && reloader != null){
                    reloader.end();
                    Call.sendMessage("[accent]Host rewound world to Wave " + state.wave + " snapshot.");
                }

                activeGroup = entry.group;
                sessionPlaytimeSec = entry.playtimeMs / 1000.0;
                autoTimerSec = 0f;
                currentAnchorGroup = entry.group;
                currentAnchorTimestamp = entry.timestampMillis;
                currentAnchorId = entry.id;

                boolean hasNewerUnpinned = false;
                for(int i = 0; i < entries.size; i++){
                    SnapshotEntry other = entries.get(i);
                    if(!other.pinned && compareEntryOrder(other, entry.timestampMillis, entry.id) > 0){
                        hasNewerUnpinned = true;
                        break;
                    }
                }
                if(hasNewerUnpinned){
                    pendingTruncateGroup = entry.group;
                    pendingTruncateAfterTimestamp = entry.timestampMillis;
                    pendingTruncateAfterId = entry.id;
                }else{
                    pendingTruncateGroup = null;
                    pendingTruncateAfterId = null;
                    pendingTruncateAfterTimestamp = 0L;
                }

                version++;
            }catch(Throwable t){
                Log.err("Failed to rewind snapshot", t);
                if(ui != null){
                    ui.showException("@save.corrupted", t);
                }
            }finally{
                rewindingActive = false;
                rewindingNow = false;
            }
        };

        if(!headless && ui != null){
            ui.loadAnd("@loading", doLoad);
        }else{
            doLoad.run();
        }
    }

    public void dispose(){
        disposed = true;
        writer.shutdown();
        try{
            writer.awaitTermination(3, TimeUnit.SECONDS);
        }catch(InterruptedException ignored){
            Thread.currentThread().interrupt();
        }
    }

    public void awaitPendingWrites(){
        synchronized(writeLock){
            long deadline = System.currentTimeMillis() + 5000L;
            while(inFlightWrites.get() > 0 && System.currentTimeMillis() < deadline){
                try{
                    writeLock.wait(50L);
                }catch(InterruptedException e){
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    public static boolean isSandboxMode(){
        return state != null && !state.isCampaign() && state.rules != null
            && (state.rules.mode() == Gamemode.sandbox || state.rules.infiniteResources);
    }

    public static String resolveGroupKey(){
        if(state == null) return "custom-unknown";
        if(state.isCampaign() && state.getSector() != null){
            return "sector-" + state.getSector().planet.name + "-" + state.getSector().id;
        }
        if(control != null && control.saves != null && control.saves.getCurrent() != null && !control.saves.getCurrent().isSector()){
            return "slot-" + control.saves.getCurrent().file.nameWithoutExtension();
        }
        String mapName = state.map != null ? state.map.name() : "unknown";
        if(isSandboxMode()){
            return "sandbox-" + sanitizeName(mapName);
        }
        return "custom-" + sanitizeName(mapName);
    }

    public static String sanitizeName(@Nullable String raw){
        if(raw == null) return "unknown";
        String stripped = Strings.stripColors(raw).replaceAll("[^a-zA-Z0-9._-]+", "_");
        stripped = stripped.replaceAll("^_+|_+$", "");
        if(stripped.isEmpty()) return "unknown";
        return stripped.length() > 48 ? stripped.substring(0, 48) : stripped;
    }

    /**
     * Pure exponential retention policy (oldest -> newest input).
     * Protects all pinned entries and the newest 5 unpinned entries, then thins older
     * unpinned entries exponentially by playtime spacing.
     */
    public static Seq<SnapshotEntry> selectPruneVictims(Seq<SnapshotEntry> chronological, int maxUnpinned, long baseIntervalMs){
        Seq<SnapshotEntry> victims = new Seq<>();
        if(chronological == null || chronological.isEmpty()) return victims;

        Seq<SnapshotEntry> unpinned = new Seq<>();
        for(int i = 0; i < chronological.size; i++){
            SnapshotEntry e = chronological.get(i);
            if(!e.pinned){
                unpinned.add(e);
            }
        }
        if(unpinned.size <= maxUnpinned) return victims;

        int protectedRecent = Math.min(DENSE_RECENT_COUNT, maxUnpinned);
        long safeBase = Math.max(1000L, baseIntervalMs);

        while(unpinned.size > maxUnpinned){
            int tailEnd = unpinned.size - protectedRecent - 1;
            int victimIdx = 0;
            if(tailEnd > 0){
                long latestPlaytime = unpinned.peek().playtimeMs;
                double bestScore = Double.POSITIVE_INFINITY;
                for(int i = 1; i <= tailEnd; i++){
                    long mergedGap = Math.max(0L, unpinned.get(i + 1).playtimeMs - unpinned.get(i - 1).playtimeMs);
                    long age = Math.max(0L, latestPlaytime - unpinned.get(i).playtimeMs);
                    double targetGap = Math.max((double)safeBase, (age - (protectedRecent - 1L) * (double)safeBase) * 0.5 + safeBase);
                    double score = mergedGap / targetGap;
                    if(score < bestScore - 1e-9){
                        bestScore = score;
                        victimIdx = i;
                    }
                }
            }
            victims.add(unpinned.remove(victimIdx));
        }

        return victims;
    }

    private void bindCurrentGame(boolean enteringFromMenu){
        unloadAllPreviews();
        entries.clear();
        pendingTruncateGroup = null;
        pendingTruncateAfterId = null;
        pendingTruncateAfterTimestamp = 0L;
        currentAnchorGroup = null;
        currentAnchorId = null;
        currentAnchorTimestamp = 0L;
        autoTimerSec = 0f;

        if(state == null || (!enteringFromMenu && state.isMenu()) || state.isEditor() || (net != null && net.client())){
            activeGroup = null;
            activeGroupIsSandbox = false;
            sessionPlaytimeSec = 0.0;
            version++;
            return;
        }

        awaitPendingWrites();

        boolean isSavedSlot = control != null && control.saves != null && control.saves.getCurrent() != null;
        activeGroup = resolveGroupKey();
        activeGroupIsSandbox = isSandboxMode();

        sessionPlaytimeSec = (isSavedSlot && control.saves.getTotalPlaytime() > 0L)
            ? control.saves.getTotalPlaytime() / 1000.0
            : 0.0;

        if(snapshotDirectory != null){
            pruneExpiredInDir(snapshotDirectory.child(activeGroup), Time.millis(), ForkQoL.snapshotRetentionDays);
        }
        loadGroupFromDisk(activeGroup);
        version++;
    }

    private void onExitToMenu(){
        String cleanupSandboxGroup = activeGroupIsSandbox ? activeGroup : null;
        unloadAllPreviews();
        entries.clear();
        activeGroup = null;
        activeGroupIsSandbox = false;
        pendingTruncateGroup = null;
        pendingTruncateAfterId = null;
        pendingTruncateAfterTimestamp = 0L;
        currentAnchorGroup = null;
        currentAnchorId = null;
        currentAnchorTimestamp = 0L;
        autoTimerSec = 0f;
        sessionPlaytimeSec = 0.0;
        version++;

        if(cleanupSandboxGroup != null && snapshotDirectory != null){
            Fi dir = snapshotDirectory.child(cleanupSandboxGroup);
            submitWrite(() -> deleteUnpinnedInDir(dir));
        }
    }

    private void loadGroupFromDisk(String group){
        if(snapshotDirectory == null) return;
        Fi dir = snapshotDirectory.child(group);
        if(!dir.exists() || !dir.isDirectory()) return;

        for(Fi file : dir.list()){
            String name = file.name();
            if(!name.endsWith("." + saveExtension) || name.endsWith(".tmp")) continue;
            try{
                if(!SaveIO.isSaveValid(file)) continue;
                SaveMeta meta = SaveIO.getMeta(file);
                boolean isPinned = name.endsWith(".pin." + saveExtension);
                String id = isPinned
                    ? name.substring(0, name.length() - (".pin." + saveExtension).length())
                    : name.substring(0, name.length() - ("." + saveExtension).length());
                String tagId = meta.tags != null ? meta.tags.get("snapshotId", id) : id;
                long pt = meta.tags != null ? Strings.parseLong(meta.tags.get("snapshotPlaytime"), meta.timePlayed) : meta.timePlayed;
                boolean manual = meta.tags != null && "manual".equals(meta.tags.get("snapshotTrigger"));
                String mapName = meta.map != null ? meta.map.name() : (meta.tags != null ? meta.tags.get("mapname", "") : "");
                boolean isSector = meta.rules != null && meta.rules.sector != null;
                Fi preview = dir.child(tagId + ".png");
                entries.add(new SnapshotEntry(
                    tagId,
                    group,
                    file,
                    preview,
                    meta.timestamp,
                    pt,
                    meta.wave,
                    manual,
                    isSector,
                    mapName,
                    isPinned
                ));
            }catch(Throwable t){
                Log.err("Skipping invalid snapshot " + name, t);
            }
        }
        entries.sort(SnapshotManager::compareEntries);
    }

    private void sweepOrphanedSandboxGroups(){
        if(snapshotDirectory == null || !snapshotDirectory.exists()) return;
        for(Fi child : snapshotDirectory.list()){
            if(child.isDirectory() && child.name().startsWith("sandbox-")){
                deleteUnpinnedInDir(child);
            }
        }
    }

    public static int deleteUnpinnedInDir(@Nullable Fi groupDir){
        if(groupDir == null || !groupDir.exists() || !groupDir.isDirectory()) return 0;
        String pinSuffix = ".pin." + saveExtension;
        String normSuffix = "." + saveExtension;

        ObjectSet<String> pinnedIds = new ObjectSet<>();
        Fi[] files = groupDir.list();
        for(Fi f : files){
            String name = f.name();
            if(name.endsWith(pinSuffix)){
                pinnedIds.add(name.substring(0, name.length() - pinSuffix.length()));
            }
        }

        int deleted = 0;
        for(Fi f : files){
            String name = f.name();
            if(name.endsWith(pinSuffix)){
                continue;
            }
            if(name.endsWith(".tmp")){
                deleteQuiet(f);
            }else if(name.endsWith(normSuffix)){
                String id = name.substring(0, name.length() - normSuffix.length());
                if(!pinnedIds.contains(id)){
                    deleteQuiet(f);
                    deleted++;
                }
            }else if(name.endsWith(".png")){
                String id = name.substring(0, name.length() - 4);
                if(!pinnedIds.contains(id)){
                    deleteQuiet(f);
                }
            }
        }

        if(deleted > 0 && pinnedIds.isEmpty() && !hasAnySnapshotFile(groupDir)){
            deleteDirQuiet(groupDir);
        }
        return deleted;
    }

    public static long parseSnapshotTimestamp(Fi file){
        String name = file.nameWithoutExtension();
        if(name.endsWith(".pin")){
            name = name.substring(0, name.length() - 4);
        }
        int underscore = name.indexOf('_');
        String tsPart = underscore > 0 ? name.substring(0, underscore) : name;
        long parsed = Strings.parseLong(tsPart, -1L);
        return parsed > 0L ? parsed : file.lastModified();
    }

    public static int pruneExpiredOnDisk(@Nullable Fi rootDir, long nowMillis, int retentionDays){
        if(rootDir == null || !rootDir.exists() || !rootDir.isDirectory()) return 0;
        if(retentionDays <= 0 || retentionDays >= ForkQoL.SNAPSHOT_RETENTION_NEVER) return 0;

        int deleted = 0;
        for(Fi child : rootDir.list()){
            if(child.isDirectory()){
                deleted += pruneExpiredInDir(child, nowMillis, retentionDays);
            }
        }
        return deleted;
    }

    public static int pruneExpiredInDir(@Nullable Fi groupDir, long nowMillis, int retentionDays){
        if(groupDir == null || !groupDir.exists() || !groupDir.isDirectory()) return 0;
        if(retentionDays <= 0 || retentionDays >= ForkQoL.SNAPSHOT_RETENTION_NEVER) return 0;

        long maxAgeMs = retentionDays * 86_400_000L;
        String pinSuffix = ".pin." + saveExtension;
        String normSuffix = "." + saveExtension;

        ObjectSet<String> pinnedIds = new ObjectSet<>();
        Fi[] files = groupDir.list();
        for(Fi f : files){
            String name = f.name();
            if(name.endsWith(pinSuffix)){
                pinnedIds.add(name.substring(0, name.length() - pinSuffix.length()));
            }
        }

        int deleted = 0;
        for(Fi f : files){
            String name = f.name();
            if(name.endsWith(pinSuffix) || name.endsWith(".tmp") || !name.endsWith(normSuffix)){
                continue;
            }
            long ts = parseSnapshotTimestamp(f);
            if(nowMillis - ts > maxAgeMs){
                String id = name.substring(0, name.length() - normSuffix.length());
                deleteQuiet(f);
                deleteQuiet(groupDir.child(id + ".png"));
                deleted++;
            }
        }

        if(deleted > 0 && pinnedIds.isEmpty() && !hasAnySnapshotFile(groupDir)){
            deleteDirQuiet(groupDir);
        }
        return deleted;
    }

    private static boolean hasAnySnapshotFile(Fi dir){
        for(Fi f : dir.list()){
            String n = f.name();
            if(n.endsWith("." + saveExtension) && !n.endsWith(".tmp")){
                return true;
            }
        }
        return false;
    }

    private long resolveCurrentPlaytimeMs(){
        if(control != null && control.saves != null && control.saves.getCurrent() != null){
            return Math.max(control.saves.getTotalPlaytime(), Math.round(sessionPlaytimeSec * 1000.0));
        }
        return Math.round(sessionPlaytimeSec * 1000.0);
    }

    private void unloadAllPreviews(){
        for(int i = 0; i < entries.size; i++){
            entries.get(i).unloadPreview();
        }
    }

    private void submitWrite(Runnable task){
        if(disposed || writer.isShutdown()) return;
        inFlightWrites.incrementAndGet();
        writer.submit(() -> {
            try{
                task.run();
            }finally{
                synchronized(writeLock){
                    inFlightWrites.decrementAndGet();
                    writeLock.notifyAll();
                }
            }
        });
    }

    private static void deleteQuiet(@Nullable Fi file){
        if(file != null && file.exists()){
            try{
                file.delete();
            }catch(Throwable ignored){
            }
        }
    }

    private static void deleteDirQuiet(@Nullable Fi dir){
        if(dir != null && dir.exists()){
            try{
                dir.deleteDirectory();
            }catch(Throwable ignored){
            }
        }
    }

    private static int compareEntries(SnapshotEntry a, SnapshotEntry b){
        int cmp = Long.compare(a.timestampMillis, b.timestampMillis);
        return cmp != 0 ? cmp : a.id.compareTo(b.id);
    }

    private static int compareEntryOrder(SnapshotEntry a, long timestampMillis, String id){
        int cmp = Long.compare(a.timestampMillis, timestampMillis);
        return cmp != 0 ? cmp : a.id.compareTo(id);
    }
}
