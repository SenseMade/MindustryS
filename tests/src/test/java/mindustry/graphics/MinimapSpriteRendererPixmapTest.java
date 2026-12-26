package mindustry.graphics;

import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;

public class MinimapSpriteRendererPixmapTest{

    private static final class TrackingPixmap extends Pixmap{
        int disposeCount;

        TrackingPixmap(int width, int height){
            super(width, height);
        }

        @Override
        public void dispose(){
            disposeCount++;
            super.dispose();
        }
    }

    private static Texture mockTexture(TextureData data){
        Texture tex = Texture.createEmpty(data);
        tex.width = data.getWidth();
        tex.height = data.getHeight();
        return tex;
    }

    @Test
    void sharedPixmapTextureDataIsNeverDisposedAndRemainsWritableAfterSessionClose(){
        // Models UI.packer's font atlas Page texture: PixmapTextureData with disposePixmap = false.
        TrackingPixmap fontAtlasPage = new TrackingPixmap(64, 64);
        fontAtlasPage.fill(0x112233ff);
        fontAtlasPage.set(10, 12, 0xffaa00ff);

        Pixmap glyph = new Pixmap(8, 8);
        glyph.fill(0xffffffff);

        try{
            PixmapTextureData sharedData = new PixmapTextureData(fontAtlasPage, false, false);
            Texture fontTex = mockTexture(sharedData);
            TextureAtlas atlas = new TextureAtlas();
            TextureAtlas.AtlasRegion region = atlas.addRegion("ui-block-icon", fontTex, 8, 8, 16, 16);

            try(MinimapSpriteRenderer.AtlasPixmapSession session = new MinimapSpriteRenderer.AtlasPixmapSession(atlas)){
                PixmapRegion pr = session.read(region);
                assertNotNull(pr, "Should read pixels from shared PixmapTextureData");
                assertEquals(0xffaa00ff, pr.get(2, 4));
            }

            // Critical invariant: UI.packer's live font atlas pixmap must NEVER be disposed!
            assertEquals(0, fontAtlasPage.disposeCount, "Shared PixmapTextureData backing pixmap must never have dispose() called");
            assertFalse(fontAtlasPage.isDisposed(), "Shared PixmapTextureData backing pixmap must remain alive after close()");
            // Must NOT mutate TextureAtlas.getPixmaps() or leave a cached AtlasRegion.pixmapRegion.
            assertFalse(atlas.getPixmaps().containsKey(fontTex), "Session must not insert borrowed texture into atlas.getPixmaps()");
            assertNull(region.pixmapRegion, "Session must not mutate AtlasRegion.pixmapRegion");

            // Simulates FreeTypeFontGenerator incrementally packing a CJK glyph into UI.packer after WorldLoadEvent.
            assertDoesNotThrow(() -> fontAtlasPage.draw(glyph, 32, 32));
            assertEquals(0xffffffff, fontAtlasPage.get(34, 34));
        }finally{
            if(!glyph.isDisposed()) glyph.dispose();
            if(!fontAtlasPage.isDisposed()) fontAtlasPage.dispose();
        }
    }

    @Test
    void callerOwnedTextureDataIsDecodedOnceAndDisposedCleanlyWithoutDanglingRegionCache(){
        int[] decodeCount = {0};
        TrackingPixmap[] lastDecoded = {null};

        // Models FileTextureData: not prepared initially, prepare() decodes fresh Pixmap, disposePixmap() == true.
        TextureData fileLikeData = new TextureData(){
            private boolean prepared = false;
            private TrackingPixmap pending = null;

            @Override public boolean isCustom(){ return false; }
            @Override public boolean isPrepared(){ return prepared; }
            @Override public void prepare(){
                assertFalse(prepared, "prepare() should only be called when not prepared");
                decodeCount[0]++;
                pending = new TrackingPixmap(32, 32);
                pending.fill(0x224466ff);
                pending.set(5, 6, 0x00ff88ff);
                lastDecoded[0] = pending;
                prepared = true;
            }
            @Override public Pixmap consumePixmap(){
                assertTrue(prepared, "consumePixmap() requires prepare()");
                Pixmap p = pending;
                pending = null;
                prepared = false;
                return p;
            }
            @Override public boolean disposePixmap(){ return true; }
            @Override public void consumeCustomData(int target){}
            @Override public int getWidth(){ return 32; }
            @Override public int getHeight(){ return 32; }
            @Override public Pixmap.Format getFormat(){ return Pixmap.Format.rgba8888; }
            @Override public boolean useMipMaps(){ return false; }
        };

        Texture fileTex = mockTexture(fileLikeData);
        TextureAtlas atlas = new TextureAtlas();
        TextureAtlas.AtlasRegion regA = atlas.addRegion("block-a", fileTex, 0, 0, 16, 16);
        TextureAtlas.AtlasRegion regB = atlas.addRegion("block-b", fileTex, 4, 4, 16, 16);

        try(MinimapSpriteRenderer.AtlasPixmapSession session = new MinimapSpriteRenderer.AtlasPixmapSession(atlas)){
            PixmapRegion prA = session.read(regA);
            PixmapRegion prB = session.read(regB);
            assertNotNull(prA);
            assertNotNull(prB);
            assertEquals(0x00ff88ff, prA.get(5, 6));
            assertEquals(0x00ff88ff, prB.get(1, 2));
            assertEquals(1, decodeCount[0], "Multiple regions on the same texture page must decode the page only once");
            assertEquals(0, lastDecoded[0].disposeCount, "Decoded pixmap must stay alive while session is open");
        }

        assertEquals(1, lastDecoded[0].disposeCount, "Caller-owned decoded pixmap must be disposed exactly once when session closes");
        assertFalse(atlas.getPixmaps().containsKey(fileTex), "Session must not pollute atlas.getPixmaps()");
        assertNull(regA.pixmapRegion, "regA.pixmapRegion must not be left dangling to a disposed pixmap");
        assertNull(regB.pixmapRegion, "regB.pixmapRegion must not be left dangling to a disposed pixmap");
    }

    @Test
    void preCachedAtlasPixmapIsBorrowedWithoutDisposal(){
        TrackingPixmap cached = new TrackingPixmap(16, 16);
        cached.fill(0xabcdefFF);
        try{
            PixmapTextureData dummyData = new PixmapTextureData(cached, false, false);
            Texture tex = mockTexture(dummyData);
            TextureAtlas atlas = new TextureAtlas();
            atlas.getPixmaps().put(tex, cached);
            TextureAtlas.AtlasRegion reg = atlas.addRegion("cached-region", tex, 0, 0, 16, 16);

            try(MinimapSpriteRenderer.AtlasPixmapSession session = new MinimapSpriteRenderer.AtlasPixmapSession(atlas)){
                PixmapRegion pr = session.read(reg);
                assertNotNull(pr);
                assertEquals(0xabcdefFF, pr.get(0, 0));
            }

            assertEquals(0, cached.disposeCount, "Pre-cached atlas pixmap must never have dispose() called");
            assertFalse(cached.isDisposed(), "Pre-cached atlas pixmap must never be disposed");
            assertSame(cached, atlas.getPixmaps().get(tex), "Pre-cached atlas entry must remain untouched");
        }finally{
            if(!cached.isDisposed()) cached.dispose();
        }
    }

    @Test
    void ownershipClassifierRejectsPixmapTextureDataAndCustomData(){
        Pixmap p = new Pixmap(4, 4);
        try{
            assertFalse(MinimapSpriteRenderer.AtlasPixmapSession.shouldDisposeDecodedPixmap(null));
            assertFalse(MinimapSpriteRenderer.AtlasPixmapSession.shouldDisposeDecodedPixmap(new PixmapTextureData(p, false, false)));
            assertFalse(MinimapSpriteRenderer.AtlasPixmapSession.shouldDisposeDecodedPixmap(new PixmapTextureData(p, false, true)));
        }finally{
            if(!p.isDisposed()) p.dispose();
        }
    }
}
