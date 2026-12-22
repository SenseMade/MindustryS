package mindustry.io;

import arc.files.*;
import arc.graphics.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.io.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.ctype.*;
import mindustry.game.*;
import mindustry.graphics.*;
import mindustry.maps.*;
import mindustry.world.*;
import mindustry.world.blocks.environment.*;
import mindustry.world.blocks.storage.*;

import java.io.*;
import java.util.zip.*;

import static mindustry.Vars.*;

/** Reads and writes map files. */
public class MapIO{
    private static final int[] pngHeader = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

    public static boolean isImage(Fi file){
        try(InputStream stream = file.read(32)){
            for(int i1 : pngHeader){
                if(stream.read() != i1){
                    return false;
                }
            }
            return true;
        }catch(IOException e){
            return false;
        }
    }

    public static Map createMap(Fi file, boolean custom) throws IOException{
        try(InputStream is = new InflaterInputStream(file.read(bufferSize)); CounterInputStream counter = new CounterInputStream(is); DataInputStream stream = new DataInputStream(counter)){
            SaveIO.readHeader(stream);
            int version = stream.readInt();
            SaveVersion ver = SaveIO.getSaveWriter(version);
            if(ver == null) throw new IOException("Unknown save version: " + version + ". Are you trying to load a save from a newer version?");
            StringMap tags = new StringMap();
            ver.readRegion("meta", stream, counter, in -> tags.putAll(ver.readStringMap(in)));
            return new Map(file, tags.getInt("width"), tags.getInt("height"), tags, custom, version, Version.build);
        }
    }

    public static void writeMap(Fi file, Map map) throws IOException{
        writeMap(file, map, true);
    }

    /** @param embed if true, assets will be embedded in the map - this is needed for external export. */
    public static void writeMap(Fi file, Map map, boolean embed) throws IOException{
        try{
            SaveIO.write(file, new SaveOptions(){{
                extraTags = map.tags;
                embedAssets = embed;
            }});
        }catch(Exception e){
            throw new IOException(e);
        }
    }

    public static void loadMap(Map map){
        SaveIO.load(map.file);
    }

    public static void loadMap(Map map, WorldContext cons){
        SaveIO.load(map.file, cons);
    }

    public static Pixmap generatePreview(Map map) throws IOException{
        map.spawns = 0;
        map.teams.clear();

        try(InputStream is = new InflaterInputStream(map.file.read(bufferSize)); CounterInputStream counter = new CounterInputStream(is); DataInputStream stream = new DataInputStream(counter)){
            SaveIO.readHeader(stream);
            int version = stream.readInt();
            SaveVersion ver = SaveIO.getSaveWriter(version);
            if(ver == null) throw new IOException("Unknown save version: " + version + ". Are you trying to load a save from a newer version?");
            ver.readRegion("meta", stream, counter, ver::readStringMap);

            int width = map.width, height = map.height;
            int len = width * height;
            short[] floorIds = new short[len];
            short[] overlayIds = new short[len];
            short[] wallIds = new short[len];
            byte[] teamIds = new byte[len];
            int[] buildCenterPos = new int[len];
            java.util.Arrays.fill(buildCenterPos, -1);
            byte[] rotations = new byte[len];
            int[] tileColorOverrides = new int[len];

            CachedTile tile = new CachedTile(){
                @Override
                public void setBlock(Block type){
                    //do not super.setBlock as that affects the current world
                    this.block = type;
                    this.build = type.newBuilding().init(this, this.team(), false, 0);
                    int idx = x + y * width;
                    if(idx >= 0 && idx < len){
                        wallIds[idx] = type.id;
                    }
                }
            };

            //version 12 has content patches here, version 11 has them after the content header
            if(ver.version >= 12) ver.skipChunk(stream);
            ver.readRegion("content", stream, counter, MapIO::readPreviewContentHeader);
            if(ver.version == 11) ver.skipChunk(stream);
            ver.readRegion("preview_map", stream, counter, in -> ver.readMap(in, new SaveReadState(new WorldContext(){
                @Override public void resize(int width, int height){}
                @Override public boolean isGenerating(){return false;}
                @Override public void begin(){
                    world.setGenerating(true);
                }
                @Override public void end(){
                    world.setGenerating(false);
                }

                @Override
                public void onReadBuilding(){
                    if(tile.build != null){
                        int size = tile.block().size;
                        int offsetx = -(size - 1) / 2;
                        int offsety = -(size - 1) / 2;
                        int centerPacked = Point2.pack(tile.x, tile.y);
                        byte teamId = (byte)tile.build.team.id;
                        byte rot = (byte)tile.build.rotation;
                        short blockId = tile.block().id;
                        for(int dx = 0; dx < size; dx++){
                            for(int dy = 0; dy < size; dy++){
                                int drawx = tile.x + dx + offsetx, drawy = tile.y + dy + offsety;
                                if(drawx >= 0 && drawx < width && drawy >= 0 && drawy < height){
                                    int didx = drawx + drawy * width;
                                    wallIds[didx] = blockId;
                                    teamIds[didx] = teamId;
                                    buildCenterPos[didx] = centerPacked;
                                    rotations[didx] = rot;
                                }
                            }
                        }

                        if(tile.build.block instanceof CoreBlock){
                            map.teams.add(tile.build.team.id);
                        }
                    }
                }

                @Override
                public Tile tile(int index){
                    tile.x = (short)(index % map.width);
                    tile.y = (short)(index / map.width);
                    return tile;
                }

                @Override
                public Tile create(int x, int y, int floorID, int overlayID, int wallID){
                    if(content.block(overlayID) == Blocks.spawn){
                        map.spawns ++;
                    }
                    int idx = x + y * width;
                    if(idx >= 0 && idx < len){
                        floorIds[idx] = (short)floorID;
                        overlayIds[idx] = (short)overlayID;
                        wallIds[idx] = (short)wallID;
                    }
                    return tile;
                }

                @Override
                public void onReadTileData(){
                    int idx = tile.x + tile.y * width;
                    if(idx < 0 || idx >= len) return;
                    Block block = tile.block();
                    Block floor = content.block(floorIds[idx]);

                    if(!block.synthetic() && block != Blocks.air){
                        int color = block.minimapColor(tile);
                        if(color != 0){
                            tileColorOverrides[idx] = color;
                        }
                    }else if(overlayIds[idx] == 0 && block == Blocks.air){
                        int color = floor.minimapColor(tile);
                        if(color != 0){
                            tileColorOverrides[idx] = color;
                        }
                    }
                }
            }){{
                preview = true;
            }}));

            return MinimapSpriteRenderer.renderMapPreview(
                width, height, floorIds, overlayIds, wallIds, teamIds, buildCenterPos, rotations, tileColorOverrides,
                MinimapSpriteRenderer.THUMBNAIL_MAX_DIM
            );
        }finally{
            content.setTemporaryMapper(null);
        }
    }

    private static void readPreviewContentHeader(DataInput stream) throws IOException{
        //reads content header while refusing to fire patch loaded event
        int mapped = stream.readUnsignedByte();

        MappableContent[][] map = new MappableContent[ContentType.all.length][0];

        for(int i = 0; i < mapped; i++){
            ContentType type = ContentType.all[stream.readByte()];
            short total = stream.readShort();
            map[type.ordinal()] = new MappableContent[total];

            for(int j = 0; j < total; j++){
                String name = stream.readUTF();
                //fallback only for blocks
                map[type.ordinal()][j] = content.getByName(type, type == ContentType.block ? SaveFileReader.fallback.get(name, name) : name);
            }
        }

        content.setTemporaryMapper(map);
    }

    public static Pixmap generatePreview(Tiles tiles){
        return MinimapSpriteRenderer.renderTilesThumbnail(tiles, MinimapSpriteRenderer.THUMBNAIL_MAX_DIM, false);
    }

    public static int colorFor(Block wall, Block floor, Block overlay, Team team){
        if(wall.synthetic()){
            return team.color.rgba();
        }
        return (((Floor)overlay).wallOre ? overlay.mapColor.rgba() : wall.solid ? wall.mapColor.rgba() : !overlay.useColor ? floor.mapColor.rgba() :
            (!(overlay instanceof OverlayFloor) ? Pixmap.blend((overlay.mapColor.rgba() & ~0xff) | 128, floor.mapColor.rgba()) : overlay.mapColor.rgba()));
    }

    public static Pixmap writeImage(Tiles tiles){
        Pixmap pix = new Pixmap(tiles.width, tiles.height);
        for(Tile tile : tiles){
            //while synthetic blocks are possible, most of their data is lost, so in order to avoid questions like
            //"why is there air under my drill" and "why are all my conveyors facing right", they are disabled
            int color = tile.block().hasColor && !tile.block().hasBuilding() ? tile.block().mapColor.rgba() : tile.floor().mapColor.rgba();
            pix.set(tile.x, tiles.height - 1 - tile.y, color);
        }
        return pix;
    }

    public static void readImage(Pixmap pixmap, Tiles tiles){
        for(Tile tile : tiles){
            int color = pixmap.get(tile.x, pixmap.height - 1 - tile.y);
            Block block = ColorMapper.get(color);

            //ignore buildings; reading images is only intended for environment tiles
            if(block.hasBuilding()) continue;

            if(block.isOverlay()){
                tile.setOverlay(block.asFloor());
            }else if(block.isFloor()){
                tile.setFloor(block.asFloor());
            }else if(block.isMultiblock()){
                tile.setBlock(block, Team.derelict, 0);
            }else{
                tile.setBlock(block);
            }
        }

        for(Tile tile : tiles){
            //default to stone floor
            if(tile.floor() == Blocks.air){
                tile.setFloor((Floor)Blocks.stone);
            }
        }
    }
}
