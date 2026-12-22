package mindustry.audio;

import arc.*;
import arc.audio.*;
import arc.files.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import arc.util.serialization.*;
import mindustry.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.defense.*;
import mindustry.world.blocks.defense.turrets.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.logic.*;
import mindustry.world.blocks.payloads.*;

import java.lang.reflect.*;

import static mindustry.Vars.*;

/**
 * Hierarchical manual audio mixer supporting:
 * Master (vanilla sfxvol/ambientvol/musicvol) x Category x Sound Clip x Entity (Block/Unit) x Part.
 * Thread-safe for concurrent reads from AudioThread and Multi-Core worker threads.
 */
public final class AudioBalancer{
    public static final String SETTINGS_KEY = "audiobalancer.v1";
    public static final long RECENTLY_PLAYED_WINDOW_MS = 15_000L;
    private static final long RECORD_PLAY_THROTTLE_MS = 500L;
    private static volatile long frameMillis = 0L;

    public static void updateFrameTime(){
        frameMillis = Time.millis();
    }

    private static long nowMillis(){
        long t = frameMillis;
        return t > 0L ? t : Time.millis();
    }

    public enum MasterKind{
        sfx, ambient, music
    }

    public enum AudioCategory{
        weapons("Weapons & Beams", MasterKind.sfx),
        explosions("Explosions", MasterKind.sfx),
        ambient("Ambient & Loops", MasterKind.ambient),
        blocks("Blocks & Building", MasterKind.sfx),
        units("Units & Movement", MasterKind.sfx),
        ui("UI & Alerts", MasterKind.sfx),
        music("Music", MasterKind.music);

        public static final AudioCategory[] all = values();
        public final String displayName;
        public final MasterKind master;
        public final String key;
        public volatile long lastPlayedMs;

        AudioCategory(String displayName, MasterKind master){
            this.displayName = displayName;
            this.master = master;
            this.key = "cat:" + name();
        }

        void markPlayed(long now){
            if(now - lastPlayedMs >= RECORD_PLAY_THROTTLE_MS){
                lastPlayedMs = now;
            }
        }
    }

    /** Thread-safe volume/mute node for any layer in the cascade. */
    public static final class GainNode{
        public final String key;
        public volatile int volumePct = 100;
        public volatile float gain = 1f;
        public volatile boolean muted = false;

        GainNode(String key){
            this.key = key;
        }

        public void set(int pct, boolean isMuted){
            int clamped = Mathf.clamp(pct, 0, 200);
            this.volumePct = clamped;
            this.gain = clamped / 100f;
            this.muted = isMuted;
        }

        public boolean isDefault(){
            return volumePct == 100 && !muted;
        }
    }

    /** Computed cascade result for UI indicators. */
    public static final class EffectiveInfo{
        public int ownPct = 100;
        public boolean ownMuted;
        public int effectivePct = 100;
        public float effectiveGain = 1f;
        public float runtimeGain = 1f;
        public @Nullable String higherMutedBy;
        public String higherSummary = "";

        public boolean hasHigherChange(){
            return higherMutedBy != null || !higherSummary.isEmpty();
        }
    }

    public static final class SoundClipEntry{
        public final String clipKey;
        public final Sound rawSound;
        public final AudioCategory category;
        public final Seq<String> usedByNames = new Seq<>();
        public volatile long lastPlayedMs;
        public volatile float cachedGain = 1f;

        SoundClipEntry(String clipKey, Sound rawSound, AudioCategory category){
            this.clipKey = clipKey;
            this.rawSound = rawSound;
            this.category = category;
        }

        public void markPlayed(long now){
            if(now - lastPlayedMs >= RECORD_PLAY_THROTTLE_MS){
                lastPlayedMs = now;
                category.markPlayed(now);
            }
        }

        public float effectiveGainFast(){
            markPlayed(nowMillis());
            return cachedGain;
        }

        public String nodeKey(){
            return "clip:" + clipKey;
        }

        public boolean isRecentlyPlayed(long nowMs){
            long t = lastPlayedMs;
            return t > 0L && nowMs - t <= RECENTLY_PLAYED_WINDOW_MS;
        }
    }

    public static final class PartEntry{
        public final EntityEntry entity;
        public final String partId;
        public final String label;
        public final String partKey;
        public final Sound rawSound;
        public final String clipKey;
        public final AudioCategory category;
        public final boolean isAmbient;
        public final @Nullable SoundClipEntry clipEntry;
        public volatile long lastPlayedMs;
        public volatile float cachedGain = 1f;

        PartEntry(EntityEntry entity, String partId, String label, String partKey, Sound rawSound, String clipKey, AudioCategory category, boolean isAmbient, @Nullable SoundClipEntry clipEntry){
            this.entity = entity;
            this.partId = partId;
            this.label = label;
            this.partKey = partKey;
            this.rawSound = rawSound;
            this.clipKey = clipKey;
            this.category = category;
            this.isAmbient = isAmbient;
            this.clipEntry = clipEntry;
        }

        public void markPlayed(long now){
            if(now - lastPlayedMs >= RECORD_PLAY_THROTTLE_MS){
                lastPlayedMs = now;
                entity.markPlayed(now);
                category.markPlayed(now);
                if(clipEntry != null) clipEntry.markPlayed(now);
            }
        }

        public boolean isRecentlyPlayed(long nowMs){
            long t = lastPlayedMs;
            return t > 0L && nowMs - t <= RECENTLY_PLAYED_WINDOW_MS;
        }
    }

    public static final class EntityEntry{
        public final String entityKey;
        public final String name;
        public final String localizedName;
        public final boolean isBlock;
        public final @Nullable TextureRegion icon;
        public final String subCategory;
        public final Seq<PartEntry> parts = new Seq<>();
        public volatile long lastPlayedMs;

        EntityEntry(String entityKey, String name, String localizedName, boolean isBlock, @Nullable TextureRegion icon, String subCategory){
            this.entityKey = entityKey;
            this.name = name;
            this.localizedName = localizedName;
            this.isBlock = isBlock;
            this.icon = icon;
            this.subCategory = subCategory;
        }

        public boolean isRecentlyPlayed(long nowMs){
            long t = lastPlayedMs;
            return t > 0L && nowMs - t <= RECENTLY_PLAYED_WINDOW_MS;
        }

        void markPlayed(long now){
            if(now - lastPlayedMs >= RECORD_PLAY_THROTTLE_MS){
                lastPlayedMs = now;
            }
        }
    }

    /** Transparent Sound proxy applying Category x Clip x Entity x Part gain at playback time. */
    public static class BalancedSound extends Sound{
        public final Sound delegate;
        public final AudioCategory category;
        public final String clipKey;
        public final @Nullable String entityKey;
        public final @Nullable String partKey;
        public final @Nullable SoundClipEntry clipEntry;
        public final @Nullable EntityEntry entityEntry;
        public final @Nullable PartEntry partEntry;
        public volatile float cachedGain = 1f;

        BalancedSound(
            Sound delegate,
            AudioCategory category,
            String clipKey,
            @Nullable String entityKey,
            @Nullable String partKey,
            @Nullable SoundClipEntry clipEntry,
            @Nullable EntityEntry entityEntry,
            @Nullable PartEntry partEntry
        ){
            this.delegate = delegate;
            this.category = category;
            this.clipKey = clipKey;
            this.entityKey = entityKey;
            this.partKey = partKey;
            this.clipEntry = clipEntry;
            this.entityEntry = entityEntry;
            this.partEntry = partEntry;
        }

        public float effectiveGain(){
            return cachedGain;
        }

        private void recordPlay(){
            long now = nowMillis();
            if(partEntry != null){
                partEntry.markPlayed(now);
            }else{
                category.markPlayed(now);
                if(clipEntry != null) clipEntry.markPlayed(now);
                if(entityEntry != null) entityEntry.markPlayed(now);
            }
        }

        @Override
        public int play(float volume, float pitch, float pan, boolean loop, boolean check, AudioBus bus){
            recordPlay();
            float gain = effectiveGain();
            if(gain <= 0.0001f) return -1;
            return delegate.play(volume * gain, pitch, pan, loop, check, bus);
        }

        @Override
        public int play(float volume, float pitch, float pan, boolean loop, boolean check){
            recordPlay();
            float gain = effectiveGain();
            if(gain <= 0.0001f) return -1;
            return delegate.play(volume * gain, pitch, pan, loop, check);
        }

        @Override
        public int play(float volume, float pitch, float pan, boolean loop){
            recordPlay();
            float gain = effectiveGain();
            if(gain <= 0.0001f) return -1;
            return delegate.play(volume * gain, pitch, pan, loop);
        }

        @Override
        public int play(float volume, float pitch, float pan){
            recordPlay();
            float gain = effectiveGain();
            if(gain <= 0.0001f) return -1;
            return delegate.play(volume * gain, pitch, pan);
        }

        @Override
        public int play(float volume){
            recordPlay();
            float gain = effectiveGain();
            if(gain <= 0.0001f) return -1;
            return delegate.play(volume * gain);
        }

        @Override
        public int play(){
            return play(1f);
        }

        @Override
        public int play(AudioBus bus){
            recordPlay();
            float gain = effectiveGain();
            if(gain <= 0.0001f) return -1;
            return delegate.play(1f * gain, 1f, 0f, false, false, bus);
        }

        @Override
        public int loop(float volume, float pitch, float pan){
            recordPlay();
            float gain = effectiveGain();
            if(gain <= 0.0001f) return -1;
            return delegate.loop(volume * gain, pitch, pan);
        }

        @Override
        public int loop(float volume){
            return loop(volume, 1f, 0f);
        }

        @Override
        public int loop(){
            return loop(1f, 1f, 0f);
        }

        @Override
        public int at(float x, float y, float pitch, float volume, boolean check){
            recordPlay();
            float gain = effectiveGain();
            if(gain <= 0.0001f) return -1;
            return delegate.at(x, y, pitch, volume * gain, check);
        }

        @Override
        public int at(float x, float y, float pitch, float volume, AudioBus bus){
            recordPlay();
            float gain = effectiveGain();
            if(gain <= 0.0001f) return -1;
            return delegate.at(x, y, pitch, volume * gain, bus);
        }

        @Override
        public int at(float x, float y, float pitch, float volume){
            return at(x, y, pitch, volume, true);
        }

        @Override
        public int at(float x, float y, float pitch){
            return at(x, y, pitch, 1f, true);
        }

        @Override
        public int at(float x, float y){
            return at(x, y, 1f, 1f, true);
        }

        @Override
        public float calcVolume(float x, float y){
            return delegate.calcVolume(x, y);
        }

        @Override
        public float calcFalloff(float x, float y){
            return delegate.calcFalloff(x, y);
        }

        @Override
        public float calcPan(float x, float y){
            return delegate.calcPan(x, y);
        }

        @Override
        public void stop(){
            delegate.stop();
        }

        @Override
        public float getLength(){
            return delegate.getLength();
        }

        @Override
        public boolean isLazy(){
            return delegate.isLazy();
        }

        @Override
        public boolean valid(){
            return delegate.valid();
        }

        @Override
        public int countPlaying(){
            return delegate.countPlaying();
        }

        @Override
        public void setPriority(float priority){
            delegate.setPriority(priority);
        }

        @Override
        public void setMaxConcurrent(int max){
            delegate.setMaxConcurrent(max);
        }

        @Override
        public void setMinInterval(long min){
            delegate.setMinInterval(min);
        }

        @Override
        public void setFalloffOffset(float offset){
            delegate.setFalloffOffset(offset);
        }

        @Override
        public void setBus(AudioBus bus){
            delegate.setBus(bus);
        }

        @Override
        public void setConcurrentGroup(int group){
            delegate.setConcurrentGroup(group);
        }

        @Override
        public String toString(){
            return "BalancedSound(" + clipKey + (partKey != null ? ", " + partKey : "") + ")";
        }
    }

    private static final ObjectMap<String, GainNode> nodes = new ObjectMap<>();
    private static final ObjectMap<Sound, SoundClipEntry> clipBySound = new ObjectMap<>();
    private static final ObjectMap<String, SoundClipEntry> clipByKey = new ObjectMap<>();
    private static final ObjectMap<Block, PartEntry> ambientPartByBlock = new ObjectMap<>();
    private static final Seq<BalancedSound> allBalancedSounds = new Seq<>();

    public static final Seq<SoundClipEntry> clips = new Seq<>();
    public static final Seq<EntityEntry> blocks = new Seq<>();
    public static final Seq<EntityEntry> units = new Seq<>();

    private static boolean installed = false;
    private static int previewVoiceId = -1;
    private static @Nullable AudioBus previewBus;
    private static volatile int version = 1;

    private AudioBalancer(){
    }

    public static int version(){
        return version;
    }

    public static synchronized GainNode getOrCreateNode(String key){
        GainNode n = nodes.get(key);
        if(n == null){
            n = new GainNode(key);
            nodes.put(key, n);
        }
        return n;
    }

    public static @Nullable GainNode getNode(String key){
        return nodes.get(key);
    }

    public static synchronized void setNode(String key, int volumePct, boolean muted, boolean persist){
        GainNode n = getOrCreateNode(key);
        n.set(volumePct, muted);
        if(n.isDefault()){
            nodes.remove(key);
        }
        recomputeCachedGains();
        version++;
        if(persist) save();
    }

    public static synchronized void resetNode(String key){
        if(nodes.remove(key) != null){
            recomputeCachedGains();
            version++;
            save();
        }
    }

    public static synchronized void resetEntity(EntityEntry entity){
        boolean changed = nodes.remove(entity.entityKey) != null;
        for(int i = 0; i < entity.parts.size; i++){
            if(nodes.remove(entity.parts.get(i).partKey) != null){
                changed = true;
            }
        }
        if(changed){
            recomputeCachedGains();
            version++;
            save();
        }
    }

    public static synchronized void resetAll(){
        if(nodes.size > 0){
            nodes.clear();
            recomputeCachedGains();
            version++;
            save();
        }
    }

    private static synchronized void recomputeCachedGains(){
        for(int i = 0; i < clips.size; i++){
            SoundClipEntry c = clips.get(i);
            c.cachedGain = getRuntimeGain(c.category, c.clipKey, null, null, true);
        }
        for(int i = 0; i < blocks.size; i++){
            EntityEntry e = blocks.get(i);
            for(int j = 0; j < e.parts.size; j++){
                PartEntry p = e.parts.get(j);
                p.cachedGain = getRuntimeGain(p.category, p.clipKey, e.entityKey, p.partKey, !p.isAmbient);
            }
        }
        for(int i = 0; i < units.size; i++){
            EntityEntry e = units.get(i);
            for(int j = 0; j < e.parts.size; j++){
                PartEntry p = e.parts.get(j);
                p.cachedGain = getRuntimeGain(p.category, p.clipKey, e.entityKey, p.partKey, !p.isAmbient);
            }
        }
        for(int i = 0; i < allBalancedSounds.size; i++){
            BalancedSound bs = allBalancedSounds.get(i);
            bs.cachedGain = getRuntimeGain(bs.category, bs.clipKey, bs.entityKey, bs.partKey, true);
        }
    }

    public static @Nullable SoundClipEntry getClipEntry(@Nullable Sound sound){
        return sound == null ? null : clipBySound.get(sound);
    }

    public static int modifiedCount(){
        return nodes.size;
    }

    public static boolean isModified(String key){
        GainNode n = nodes.get(key);
        return n != null && !n.isDefault();
    }

    public static boolean isEntityModified(EntityEntry entity){
        if(isModified(entity.entityKey)) return true;
        for(int i = 0; i < entity.parts.size; i++){
            if(isModified(entity.parts.get(i).partKey)) return true;
        }
        return false;
    }

    public static float getCategoryGain(AudioCategory cat){
        GainNode n = nodes.get(cat.key);
        if(n == null) return 1f;
        return n.muted ? 0f : n.gain;
    }

    public static float getNodeGain(@Nullable String key){
        if(key == null) return 1f;
        GainNode n = nodes.get(key);
        if(n == null) return 1f;
        return n.muted ? 0f : n.gain;
    }

    public static float getRuntimeGain(
        AudioCategory category,
        @Nullable String clipKey,
        @Nullable String entityKey,
        @Nullable String partKey,
        boolean applyCategoryBusCheck
    ){
        if(nodes.isEmpty()) return 1f;
        float g = 1f;
        // UI category is applied directly on SoundControl.uiBus; skip multiplying again here.
        if(!applyCategoryBusCheck || category != AudioCategory.ui){
            g *= getCategoryGain(category);
            if(g <= 0.0001f) return 0f;
        }
        if(clipKey != null){
            g *= getNodeGain("clip:" + clipKey);
            if(g <= 0.0001f) return 0f;
        }
        if(entityKey != null){
            g *= getNodeGain(entityKey);
            if(g <= 0.0001f) return 0f;
        }
        if(partKey != null){
            g *= getNodeGain(partKey);
            if(g <= 0.0001f) return 0f;
        }
        return g;
    }

    public static float getRawSoundGain(@Nullable Sound sound){
        if(sound == null || sound == Sounds.none || sound == Sounds.unset) return 1f;
        if(sound instanceof BalancedSound bs){
            bs.recordPlay();
            return bs.cachedGain;
        }
        SoundClipEntry clip = clipBySound.get(sound);
        if(clip == null) return 1f;
        return clip.effectiveGainFast();
    }

    public static float getSoundGain(@Nullable Sound sound){
        return getRawSoundGain(sound);
    }

    public static float getAmbientGain(@Nullable Block block){
        if(block == null) return 1f;
        PartEntry part = ambientPartByBlock.get(block);
        if(part == null){
            return getRawSoundGain(block.ambientSound);
        }
        float gain = part.cachedGain;
        if(gain > 0.0001f){
            part.markPlayed(nowMillis());
        }
        return gain;
    }

    public static Sound unwrap(Sound s){
        return s instanceof BalancedSound bs ? bs.delegate : s;
    }

    public static int getMasterPct(MasterKind master){
        if(Core.settings == null) return 100;
        return switch(master){
            case sfx -> Core.settings.getInt("sfxvol", 100);
            case ambient -> Core.settings.getInt("ambientvol", 100);
            case music -> Core.settings.getInt("musicvol", 100);
        };
    }

    private static String masterLabel(MasterKind master){
        return switch(master){
            case sfx -> "Master SFX";
            case ambient -> "Master Ambient";
            case music -> "Master Music";
        };
    }

    public static EffectiveInfo computeEffective(
        @Nullable AudioCategory category,
        @Nullable String clipKey,
        @Nullable String entityKey,
        @Nullable String partKey,
        @Nullable String ownKey
    ){
        EffectiveInfo info = new EffectiveInfo();
        GainNode ownNode = ownKey != null ? nodes.get(ownKey) : null;
        info.ownPct = ownNode != null ? ownNode.volumePct : 100;
        info.ownMuted = ownNode != null && ownNode.muted;

        StringBuilder higher = new StringBuilder();
        float full = 1f;
        float runtime = 1f;

        if(category != null){
            int mPct = getMasterPct(category.master);
            full *= mPct / 100f;
            if(mPct == 0 && info.higherMutedBy == null){
                info.higherMutedBy = masterLabel(category.master);
            }else if(mPct != 100){
                appendSummary(higher, masterLabel(category.master) + " " + mPct + "%");
            }

            boolean isOwn = category.key.equals(ownKey);
            GainNode cn = nodes.get(category.key);
            if(cn != null){
                full *= cn.muted ? 0f : cn.gain;
                if(category != AudioCategory.ui){
                    runtime *= cn.muted ? 0f : cn.gain;
                }
                if(!isOwn){
                    if(cn.muted && info.higherMutedBy == null){
                        info.higherMutedBy = category.displayName;
                    }else if(cn.volumePct != 100){
                        appendSummary(higher, category.displayName + " " + cn.volumePct + "%");
                    }
                }
            }
        }

        if(clipKey != null){
            String ck = "clip:" + clipKey;
            boolean isOwn = ck.equals(ownKey);
            GainNode cn = nodes.get(ck);
            if(cn != null){
                full *= cn.muted ? 0f : cn.gain;
                runtime *= cn.muted ? 0f : cn.gain;
                if(!isOwn){
                    if(cn.muted && info.higherMutedBy == null){
                        info.higherMutedBy = clipKey;
                    }else if(cn.volumePct != 100){
                        appendSummary(higher, clipKey + " " + cn.volumePct + "%");
                    }
                }
            }
        }

        if(entityKey != null){
            boolean isOwn = entityKey.equals(ownKey);
            GainNode en = nodes.get(entityKey);
            if(en != null){
                full *= en.muted ? 0f : en.gain;
                runtime *= en.muted ? 0f : en.gain;
                if(!isOwn){
                    String eLabel = entityKey.startsWith("block:") ? entityKey.substring(6) : entityKey.startsWith("unit:") ? entityKey.substring(5) : entityKey;
                    if(en.muted && info.higherMutedBy == null){
                        info.higherMutedBy = eLabel;
                    }else if(en.volumePct != 100){
                        appendSummary(higher, eLabel + " " + en.volumePct + "%");
                    }
                }
            }
        }

        if(partKey != null){
            GainNode pn = nodes.get(partKey);
            if(pn != null){
                full *= pn.muted ? 0f : pn.gain;
                runtime *= pn.muted ? 0f : pn.gain;
            }
        }

        info.effectiveGain = full;
        info.runtimeGain = runtime;
        info.effectivePct = Math.round(full * 100f);
        info.higherSummary = higher.toString();
        return info;
    }

    private static void appendSummary(StringBuilder sb, String part){
        if(sb.length() > 0) sb.append(", ");
        sb.append(part);
    }

    public static AudioCategory classifyClip(String pathOrName){
        if(pathOrName == null) return AudioCategory.blocks;
        String lower = pathOrName.toLowerCase(java.util.Locale.ROOT).replace('\\', '/');
        if(lower.contains("/shoot/") || lower.contains("/beams/") || lower.contains("/charge/")) return AudioCategory.weapons;
        if(lower.contains("/explosions/")) return AudioCategory.explosions;
        if(lower.contains("/loops/") || lower.contains("/environment/")) return AudioCategory.ambient;
        if(lower.contains("/movement/")) return AudioCategory.units;
        if(lower.contains("/ui/")) return AudioCategory.ui;
        if(lower.contains("/block/")) return AudioCategory.blocks;

        if(lower.startsWith("shoot") || lower.startsWith("beam") || lower.startsWith("charge")) return AudioCategory.weapons;
        if(lower.contains("explod") || lower.contains("wreck") || lower.startsWith("explosion")) return AudioCategory.explosions;
        if(lower.startsWith("loop") || lower.contains("wind") || lower.contains("rain")) return AudioCategory.ambient;
        if(lower.contains("step") || lower.contains("move")) return AudioCategory.units;
        if(lower.startsWith("ui") || lower.equals("wavespawn")) return AudioCategory.ui;
        return AudioCategory.blocks;
    }

    public static String saveToString(){
        Jval obj = Jval.newObject();
        for(ObjectMap.Entry<String, GainNode> e : nodes){
            GainNode n = e.value;
            if(n.isDefault()) continue;
            Jval entry = Jval.newObject();
            entry.put("v", n.volumePct);
            if(n.muted) entry.put("m", true);
            obj.put(e.key, entry);
        }
        return obj.toString(Jval.Jformat.plain);
    }

    public static synchronized void loadFromString(@Nullable String json){
        nodes.clear();
        if(json == null || json.isEmpty()){
            recomputeCachedGains();
            version++;
            return;
        }
        try{
            Jval parsed = Jval.read(json);
            if(!parsed.isObject()){
                recomputeCachedGains();
                return;
            }
            for(ObjectMap.Entry<String, Jval> e : parsed.asObject()){
                Jval val = e.value;
                if(val != null && val.isObject()){
                    int pct = Mathf.clamp(val.getInt("v", 100), 0, 200);
                    boolean muted = val.getBool("m", false);
                    if(pct != 100 || muted){
                        GainNode n = new GainNode(e.key);
                        n.set(pct, muted);
                        nodes.put(e.key, n);
                    }
                }
            }
        }catch(Throwable t){
            Log.err("Failed to load AudioBalancer settings", t);
        }
        recomputeCachedGains();
        version++;
    }

    public static void save(){
        if(Core.settings != null){
            Core.settings.put(SETTINGS_KEY, saveToString());
        }
    }

    public static void load(){
        if(Core.settings != null){
            loadFromString(Core.settings.getString(SETTINGS_KEY, ""));
        }
    }

    public static float computePreviewVolume(@Nullable AudioCategory category, float effectiveGain){
        if(effectiveGain <= 0.0001f || Float.isNaN(effectiveGain)) return 0f;
        float vol = effectiveGain;
        if(category != AudioCategory.ui && category != AudioCategory.music){
            vol *= SoundControl.computeSoundBusVolume(true, false);
        }
        return Mathf.clamp(vol, 0f, 4f);
    }

    public static void previewSound(@Nullable Sound raw, @Nullable AudioCategory category, float effectiveGain){
        if(headless || raw == null || raw == Sounds.none || raw == Sounds.unset || Core.audio == null) return;
        stopPreview();
        float vol = computePreviewVolume(category, effectiveGain);
        if(vol <= 0.0001f) return;
        Sound target = unwrap(raw);
        if(previewBus == null){
            previewBus = new AudioBus();
            previewBus.setVolume(1f);
        }
        if(!previewBus.playing()){
            previewBus.play();
        }
        previewVoiceId = target.play(Math.max(0.001f, vol), 1f, 0f, false, false, previewBus);
    }

    public static void stopPreview(){
        if(previewVoiceId > 0 && Core.audio != null){
            try{
                Core.audio.stop(previewVoiceId);
            }catch(Throwable ignored){
            }
            previewVoiceId = -1;
        }
    }

    public static synchronized void install(){
        load();
        if(installed) return;
        installed = true;

        clips.clear();
        blocks.clear();
        units.clear();
        clipBySound.clear();
        clipByKey.clear();
        ambientPartByBlock.clear();
        allBalancedSounds.clear();

        // 1. Register all sound clips from Assets + Sounds class fields
        if(Core.assets != null){
            Seq<Sound> loadedSounds = Core.assets.getAll(Sound.class, new Seq<>());
            for(int i = 0; i < loadedSounds.size; i++){
                Sound s = loadedSounds.get(i);
                if(s == null || s == Sounds.none || s == Sounds.unset) continue;
                String fileName = Core.assets.getAssetFileName(s);
                String clipKey = fileName != null ? Fi.get(fileName).nameWithoutExtension() : s.toString();
                registerClip(clipKey, s, classifyClip(fileName != null ? fileName : clipKey));
            }
        }
        try{
            for(Field f : Sounds.class.getFields()){
                if(!Modifier.isStatic(f.getModifiers()) || f.getType() != Sound.class) continue;
                Sound s = (Sound)f.get(null);
                if(s == null || s == Sounds.none || s == Sounds.unset) continue;
                if(!clipBySound.containsKey(s)){
                    registerClip(f.getName(), s, classifyClip(f.getName()));
                }
            }
        }catch(Throwable t){
            Log.err("AudioBalancer Sounds scan failed", t);
        }

        // 2. Discover Blocks and wrap non-ambient sound fields
        if(content != null){
            for(Block b : content.blocks()){
                if(b == null) continue;
                EntityEntry entry = new EntityEntry("block:" + b.name, b.name, b.localizedName, true, b.uiIcon, b.category.name());

                if(isRealSound(b.ambientSound)){
                    PartEntry p = addPart(entry, "ambient", "Ambient Loop", b.ambientSound, AudioCategory.ambient, true);
                    ambientPartByBlock.put(b, p);
                }
                if(isRealSound(b.placeSound)){
                    PartEntry p = addPart(entry, "place", "Place", b.placeSound, AudioCategory.blocks, false);
                    b.placeSound = wrap(p);
                }
                if(isRealSound(b.breakSound)){
                    PartEntry p = addPart(entry, "break", "Break / Remove", b.breakSound, AudioCategory.blocks, false);
                    b.breakSound = wrap(p);
                }
                if(isRealSound(b.destroySound)){
                    PartEntry p = addPart(entry, "destroy", "Destroy", b.destroySound, AudioCategory.explosions, false);
                    b.destroySound = wrap(p);
                }
                if((b.configurable || b instanceof SwitchBlock) && isRealSound(b.configureSound)){
                    PartEntry p = addPart(entry, "configure", "Configure", b.configureSound, AudioCategory.blocks, false);
                    b.configureSound = wrap(p);
                }

                // Known subclass sound fields + generic reflection fallback for modded blocks
                if(b instanceof Turret t){
                    if(isRealSound(t.shootSound)) t.shootSound = wrap(addPart(entry, "shoot", "Shoot", t.shootSound, AudioCategory.weapons, false));
                    if(isRealSound(t.chargeSound)) t.chargeSound = wrap(addPart(entry, "charge", "Charge", t.chargeSound, AudioCategory.weapons, false));
                    if(isRealSound(t.loopSound)) t.loopSound = wrap(addPart(entry, "loop", "Active Loop", t.loopSound, AudioCategory.weapons, false));
                }else if(b instanceof ForceProjector fp){
                    if(isRealSound(fp.hitSound)) fp.hitSound = wrap(addPart(entry, "hit", "Shield Hit", fp.hitSound, AudioCategory.blocks, false));
                    if(isRealSound(fp.breakSound)) fp.breakSound = wrap(addPart(entry, "shieldBreak", "Shield Break", fp.breakSound, AudioCategory.explosions, false));
                }else if(b instanceof MendProjector mp){
                    if(isRealSound(mp.mendSound)) mp.mendSound = wrap(addPart(entry, "mend", "Mend Wave", mp.mendSound, AudioCategory.blocks, false));
                }else if(b instanceof MassDriver md){
                    if(isRealSound(md.shootSound)) md.shootSound = wrap(addPart(entry, "shoot", "Shoot", md.shootSound, AudioCategory.blocks, false));
                    if(isRealSound(md.receiveSound)) md.receiveSound = wrap(addPart(entry, "receive", "Receive", md.receiveSound, AudioCategory.blocks, false));
                }else if(b instanceof PayloadMassDriver pmd){
                    if(isRealSound(pmd.shootSound)) pmd.shootSound = wrap(addPart(entry, "shoot", "Shoot", pmd.shootSound, AudioCategory.blocks, false));
                    if(isRealSound(pmd.receiveSound)) pmd.receiveSound = wrap(addPart(entry, "receive", "Receive", pmd.receiveSound, AudioCategory.blocks, false));
                }else if(b instanceof Door d){
                    if(isRealSound(d.doorSound)) d.doorSound = wrap(addPart(entry, "door", "Door Toggle", d.doorSound, AudioCategory.blocks, false));
                }else if(b instanceof AutoDoor ad){
                    if(isRealSound(ad.doorSound)) ad.doorSound = wrap(addPart(entry, "door", "Door Toggle", ad.doorSound, AudioCategory.blocks, false));
                }else if(b instanceof ShockwaveTower st){
                    if(isRealSound(st.shootSound)) st.shootSound = wrap(addPart(entry, "shoot", "Shockwave", st.shootSound, AudioCategory.weapons, false));
                }else if(b instanceof Wall w){
                    if(isRealSound(w.lightningSound)) w.lightningSound = wrap(addPart(entry, "lightning", "Lightning", w.lightningSound, AudioCategory.weapons, false));
                    if(isRealSound(w.deflectSound)) w.deflectSound = wrap(addPart(entry, "deflect", "Deflect", w.deflectSound, AudioCategory.blocks, false));
                }else if(b instanceof SwitchBlock sb){
                    if(isRealSound(sb.clickSound)) sb.clickSound = wrap(addPart(entry, "click", "Toggle", sb.clickSound, AudioCategory.blocks, false));
                }

                wrapExtraPublicSoundFields(b, entry);

                if(!entry.parts.isEmpty()){
                    blocks.add(entry);
                }
            }

            // 3. Discover Units and wrap sound fields + weapons
            for(UnitType u : content.units()){
                if(u == null) continue;
                EntityEntry entry = new EntityEntry("unit:" + u.name, u.name, u.localizedName, false, u.uiIcon, "units");

                if(isRealSound(u.loopSound)) u.loopSound = wrap(addPart(entry, "loop", "Loop", u.loopSound, AudioCategory.ambient, false));
                if(isRealSound(u.stepSound)) u.stepSound = wrap(addPart(entry, "step", "Footstep", u.stepSound, AudioCategory.units, false));
                if(isRealSound(u.moveSound)) u.moveSound = wrap(addPart(entry, "move", "Move", u.moveSound, AudioCategory.units, false));
                if(isRealSound(u.tankMoveSound)) u.tankMoveSound = wrap(addPart(entry, "tankMove", "Treads", u.tankMoveSound, AudioCategory.units, false));
                if(isRealSound(u.deathSound)) u.deathSound = wrap(addPart(entry, "death", "Death", u.deathSound, AudioCategory.explosions, false));
                if(isRealSound(u.wreckSound)) u.wreckSound = wrap(addPart(entry, "wreck", "Wreck Fall", u.wreckSound, AudioCategory.explosions, false));

                for(int wIdx = 0; wIdx < u.weapons.size; wIdx++){
                    Weapon w = u.weapons.get(wIdx);
                    if(w == null) continue;
                    String wName = (w.name != null && !w.name.isEmpty()) ? w.name : ("weapon" + (wIdx + 1));
                    if(isRealSound(w.shootSound)){
                        w.shootSound = wrap(addPart(entry, "w" + wIdx + "_shoot", "Weapon: " + wName, w.shootSound, AudioCategory.weapons, false));
                    }
                    if(isRealSound(w.initialShootSound)){
                        w.initialShootSound = wrap(addPart(entry, "w" + wIdx + "_init", "Initial: " + wName, w.initialShootSound, AudioCategory.weapons, false));
                    }
                    if(isRealSound(w.chargeSound)){
                        w.chargeSound = wrap(addPart(entry, "w" + wIdx + "_charge", "Charge: " + wName, w.chargeSound, AudioCategory.weapons, false));
                    }
                }

                if(!entry.parts.isEmpty()){
                    units.add(entry);
                }
            }
        }

        clips.sort((a, b) -> a.clipKey.compareToIgnoreCase(b.clipKey));
        blocks.sort((a, b) -> a.localizedName.compareToIgnoreCase(b.localizedName));
        units.sort((a, b) -> a.localizedName.compareToIgnoreCase(b.localizedName));
        recomputeCachedGains();
    }

    private static void wrapExtraPublicSoundFields(Object obj, EntityEntry entry){
        Class<?> cls = obj.getClass();
        while(cls != null && cls != Block.class && cls != Object.class){
            for(Field f : cls.getDeclaredFields()){
                if(f.getType() != Sound.class || !Modifier.isPublic(f.getModifiers()) || Modifier.isStatic(f.getModifiers()) || Modifier.isFinal(f.getModifiers())){
                    continue;
                }
                try{
                    Object val = f.get(obj);
                    if(val instanceof Sound s && !(s instanceof BalancedSound) && isRealSound(s)){
                        String fn = f.getName();
                        String label = Strings.capitalize(Strings.insertSpaces(fn));
                        AudioCategory cat = classifyClip(fn);
                        PartEntry p = addPart(entry, fn, label, s, cat, false);
                        f.set(obj, wrap(p));
                    }
                }catch(Throwable ignored){
                }
            }
            cls = cls.getSuperclass();
        }
    }

    private static boolean isRealSound(@Nullable Sound s){
        return s != null && s != Sounds.none && s != Sounds.unset;
    }

    private static SoundClipEntry registerClip(String clipKey, Sound sound, AudioCategory category){
        Sound raw = unwrap(sound);
        SoundClipEntry existing = clipBySound.get(raw);
        if(existing != null) return existing;
        SoundClipEntry entry = new SoundClipEntry(clipKey, raw, category);
        clipBySound.put(raw, entry);
        clipByKey.put(clipKey, entry);
        clips.add(entry);
        return entry;
    }

    private static PartEntry addPart(EntityEntry entity, String partId, String label, Sound sound, AudioCategory fallbackCat, boolean isAmbient){
        Sound raw = unwrap(sound);
        SoundClipEntry clip = clipBySound.get(raw);
        if(clip == null){
            clip = registerClip(entity.name + "_" + partId, raw, fallbackCat);
        }
        if(!clip.usedByNames.contains(entity.localizedName)){
            clip.usedByNames.add(entity.localizedName);
        }
        String partKey = "part:" + entity.entityKey + ":" + partId;
        PartEntry p = new PartEntry(entity, partId, label, partKey, raw, clip.clipKey, fallbackCat, isAmbient, clip);
        entity.parts.add(p);
        return p;
    }

    private static BalancedSound wrap(PartEntry part){
        SoundClipEntry clip = part.clipEntry != null ? part.clipEntry : clipByKey.get(part.clipKey);
        BalancedSound bs = new BalancedSound(part.rawSound, part.category, part.clipKey, part.entity.entityKey, part.partKey, clip, part.entity, part);
        allBalancedSounds.add(bs);
        return bs;
    }
}
