package mindustry.ui.fragments;

import arc.*;
import arc.Graphics.Cursor.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.input.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.Tooltip.*;
import arc.scene.ui.layout.Stack;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.ai.*;
import mindustry.ai.types.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.entities.*;
import mindustry.entities.units.*;
import mindustry.game.EventType.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.input.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.world.*;
import mindustry.world.blocks.ConstructBlock.*;
import mindustry.world.blocks.environment.*;
import mindustry.world.meta.*;

import java.util.*;

import static mindustry.Vars.*;

public class PlacementFragment{
    final int rowWidth = 4;

    public Category currentCategory = Category.distribution;
    boolean environmentMode = false;
    @Nullable Block selectedEnvironmentBlock = null;
    float environmentScrollY = 0f;
    int lastRevealedCount = -1;

    Seq<Block> returnArray = new Seq<>(), returnArray2 = new Seq<>();
    Seq<Block> returnEnvArray = new Seq<>();
    Seq<Category> returnCatArray = new Seq<>();
    private @Nullable Runnable rebuildCategoryAction;
    private @Nullable ButtonGroup<ImageButton> categoryButtonGroup;
    boolean[] categoryEmpty = new boolean[Category.all.length];
    ObjectMap<Category,Block> selectedBlocks = new ObjectMap<>();
    ObjectFloatMap<Category> scrollPositions = new ObjectFloatMap<>();
    @Nullable Block menuHoverBlock;
    @Nullable Displayable hover;
    @Nullable Building lastFlowBuild, nextFlowBuild;
    @Nullable Object lastDisplayState;
    @Nullable Team lastTeam;
    boolean wasHovered, lastEnemyHoverInfo, wasHeld, wasLockedMode;
    @Nullable Displayable heldTarget, lockedTarget, stickerSpectatingTarget;
    int heldUnitId = -1, lockedUnitId = -1;
    boolean lockedPermanentlyLost, lockedLost;
    boolean stickerPressed, draggingSticker;
    boolean suppressSelectUntilRelease, suppressRightUntilRelease;
    float stickerPressStageX, stickerPressStageY, stickerDragStageX, stickerDragStageY;
    @Nullable StickerCardTable stickerCard;
    @Nullable Table stickerContent;
    @Nullable Element dragOverlay;
    private @Nullable Runnable stickerClickAction;
    private static @Nullable Shader grayscaleShader;
    private static boolean grayscaleShaderAttempted = false;
    Table blockTable, toggler, topTable, blockCatTable, commandTable;
    Stack mainStack;
    ScrollPane blockPane;
    Runnable rebuildCommand;
    boolean blockSelectEnd, wasCommandMode;
    int blockSelectSeq;
    long blockSelectSeqMillis;
    KeyBind[] blockSelect = {
        Binding.blockSelect01,
        Binding.blockSelect02,
        Binding.blockSelect03,
        Binding.blockSelect04,
        Binding.blockSelect05,
        Binding.blockSelect06,
        Binding.blockSelect07,
        Binding.blockSelect08,
        Binding.blockSelect09,
        Binding.blockSelect10,
        Binding.blockSelectLeft,
        Binding.blockSelectRight,
        Binding.blockSelectUp,
        Binding.blockSelectDown
    };

    public PlacementFragment(){
        Events.on(WorldLoadEvent.class, event -> {
            Core.app.post(() -> {
                currentCategory = Category.distribution;
                environmentMode = false;
                selectedEnvironmentBlock = null;
                environmentScrollY = 0f;
                lastRevealedCount = -1;
                if(control != null && control.input != null){
                    control.input.block = null;
                }
                resetLockAndHoldState();
                rebuild();
            });
        });

        Events.run(Trigger.unitCommandChange, () -> {
            if(rebuildCommand != null){
                rebuildCommand.run();
            }
        });

        Events.on(UnlockEvent.class, event -> {
            if(event.content instanceof Block){
                rebuild();
            }
        });

        Events.on(ResetEvent.class, event -> {
            selectedBlocks.clear();
            environmentMode = false;
            selectedEnvironmentBlock = null;
            environmentScrollY = 0f;
            lastRevealedCount = -1;
            hover = null;
            lastDisplayState = null;
            resetLockAndHoldState();
            updateFlowTracking(null);
        });

        Events.run(Trigger.update, () -> {
            updateInfoHold();
            updateLockedState();
            updateFlowTracking(currentFlowTarget());
        });
    }

    public static @Nullable Building resolveFlowBuild(boolean gameActive, boolean hudShown, @Nullable Block menuHoverBlock, @Nullable Block inputBlock, @Nullable Displayable hover){
        if(!gameActive || !hudShown || menuHoverBlock != null || inputBlock != null){
            return null;
        }
        if(hover instanceof Building build){
            return (build.tile != null ? build.isValid() : !build.dead()) ? build : null;
        }
        return null;
    }

    @Nullable Building currentFlowTarget(){
        Displayable flowHover = heldTarget != null ? null : (lockedTarget != null ? (lockedLost ? null : lockedTarget) : hover);
        boolean bypassBuildBlock = heldTarget != null || lockedTarget != null;
        return resolveFlowBuild(
            state.isGame(),
            ui != null && ui.hudfrag != null && ui.hudfrag.shown(),
            bypassBuildBlock ? null : menuHoverBlock,
            bypassBuildBlock ? null : (control != null && control.input != null ? control.input.block : null),
            flowHover
        );
    }

    public static boolean isLockableTarget(@Nullable Displayable target){
        return target instanceof Building || target instanceof Unit;
    }

    public static boolean shouldHighlightSpectated(@Nullable Displayable target){
        if(target instanceof Building b){
            return b.isValid();
        }
        if(target instanceof Unit u){
            return u.isValid() && !u.isPlayer();
        }
        return false;
    }

    public static boolean isTargetAlive(@Nullable Displayable target, int expectedUnitId){
        if(target instanceof Building b){
            return b.isValid();
        }
        if(target instanceof Unit u){
            return u.isAdded() && !u.dead && u.id == expectedUnitId;
        }
        return false;
    }

    public static boolean isTargetVisibleToTeam(@Nullable Displayable target, int expectedUnitId, @Nullable Team team, boolean enemyHoverInfo){
        if(!isTargetAlive(target, expectedUnitId)) return false;
        if(target instanceof Building b){
            return team == null || !b.inFogTo(team);
        }
        if(target instanceof Unit u){
            return team == null || (!u.inFogTo(team) && (u.team == team || enemyHoverInfo));
        }
        return false;
    }

    public static @Nullable TextureRegion targetIcon(@Nullable Displayable target){
        if(target instanceof Building b && b.block != null){
            return b.block.fullIcon.found() ? b.block.fullIcon : b.block.uiIcon;
        }
        if(target instanceof Unit u && u.type != null){
            return u.type.fullIcon.found() ? u.type.fullIcon : u.type.uiIcon;
        }
        return null;
    }

    static boolean isLockModifierDown(){
        if(Core.input == null) return false;
        KeyCode bound = Binding.lockInfo.value.key;
        return Core.input.keyDown(Binding.lockInfo)
            || (bound == KeyCode.altLeft && Core.input.keyDown(KeyCode.altRight))
            || (bound == KeyCode.controlLeft && Core.input.keyDown(KeyCode.controlRight))
            || (bound == KeyCode.shiftLeft && Core.input.keyDown(KeyCode.shiftRight));
    }

    public static @Nullable Shader getGrayscaleShader(){
        if(grayscaleShaderAttempted) return grayscaleShader;
        grayscaleShaderAttempted = true;
        if(headless || Core.gl20 == null) return null;
        try{
            grayscaleShader = new Shader(
                """
                attribute vec4 a_position;
                attribute vec4 a_color;
                attribute vec2 a_texCoord0;
                attribute vec4 a_mix_color;
                uniform mat4 u_projTrans;
                varying vec4 v_color;
                varying vec4 v_mix_color;
                varying vec2 v_texCoords;

                void main(){
                    v_color = a_color;
                    v_mix_color = a_mix_color;
                    v_texCoords = a_texCoord0;
                    gl_Position = u_projTrans * a_position;
                }
                """,
                """
                varying lowp vec4 v_color;
                varying lowp vec4 v_mix_color;
                varying vec2 v_texCoords;
                uniform sampler2D u_texture;

                void main(){
                    vec4 c = texture2D(u_texture, v_texCoords);
                    vec4 col = v_color * mix(c, vec4(v_mix_color.rgb, c.a), v_mix_color.a);
                    float gray = dot(col.rgb, vec3(0.299, 0.587, 0.114));
                    gl_FragColor = vec4(vec3(gray), col.a);
                }
                """
            );
        }catch(Throwable t){
            grayscaleShader = null;
        }
        return grayscaleShader;
    }

    public boolean isHoldingInfoTarget(){
        return heldTarget != null;
    }

    public boolean isSuppressingWorldSelect(){
        return heldTarget != null || suppressSelectUntilRelease;
    }

    public boolean isSuppressingWorldRightClick(){
        return heldTarget != null || suppressRightUntilRelease;
    }

    static boolean isQuickDropModifierDown(){
        return isLockModifierDown();
    }

    public boolean tryQuickDropInfoHold(){
        if(heldTarget == null) return false;
        if(isTargetAlive(heldTarget, heldUnitId)){
            lockTarget(heldTarget);
        }
        heldTarget = null;
        heldUnitId = -1;
        lastDisplayState = null;
        suppressSelectUntilRelease = Core.input != null && Core.input.keyDown(Binding.select);
        suppressRightUntilRelease = Core.input != null && (Core.input.keyDown(Binding.quickLockInfo) || Core.input.keyDown(KeyCode.mouseRight));
        return true;
    }

    public @Nullable Displayable lockedTarget(){
        return lockedTarget;
    }

    public boolean isLockedLost(){
        return lockedTarget != null && lockedLost;
    }

    public boolean isCarryingExternalSticker(){
        return heldTarget != null || (draggingSticker && lockedTarget != null);
    }

    public @Nullable Displayable stickerSpectatedTarget(){
        updateLockedState();
        return stickerSpectatingTarget;
    }

    public static boolean canFocusProcessor(@Nullable Building controller, @Nullable Team viewerTeam, boolean allowEnemyHover){
        return controller != null && controller.isValid() && controller.displayable()
            && isTargetVisibleToTeam(controller, -1, viewerTeam, allowEnemyHover);
    }

    void setPendingStickerClick(@Nullable Runnable action){
        stickerClickAction = action;
    }

    public boolean focusProcessor(@Nullable Building processor){
        if(processor == null || control == null || control.input == null) return false;
        Team team = player != null ? player.team() : null;
        if(!canFocusProcessor(processor, team, ForkQoL.enemyHoverInfo)) return false;
        control.input.spectating = null;
        control.input.panCamera(Tmp.v1.set(processor.x, processor.y));
        stickerSpectatingTarget = processor;
        return true;
    }

    public void focusLockedTarget(){
        if(lockedTarget == null || lockedLost) return;
        focusTarget(lockedTarget);
    }

    public void focusTarget(@Nullable Displayable target){
        if(target == null || control == null || control.input == null) return;
        if(target instanceof Unit u){
            control.input.spectate(u);
            stickerSpectatingTarget = u;
        }else if(target instanceof Building b){
            control.input.panCamera(Tmp.v1.set(b.x, b.y));
            stickerSpectatingTarget = b;
        }
    }

    private void resetLockAndHoldState(){
        if(control != null && control.input != null && control.input.spectating != null && control.input.spectating == lockedTarget){
            control.input.spectating = null;
        }
        heldTarget = null;
        heldUnitId = -1;
        lockedTarget = null;
        stickerSpectatingTarget = null;
        lockedUnitId = -1;
        lockedPermanentlyLost = false;
        lockedLost = false;
        wasHeld = false;
        wasLockedMode = false;
        stickerPressed = false;
        draggingSticker = false;
        stickerCard = null;
        stickerContent = null;
        stickerClickAction = null;
        suppressSelectUntilRelease = false;
        suppressRightUntilRelease = false;
    }

    public void lockTarget(@Nullable Displayable target){
        if(!isLockableTarget(target)) return;
        if(control != null && control.input != null && control.input.spectating != null && control.input.spectating == lockedTarget && lockedTarget != target){
            control.input.spectating = null;
        }
        if(lockedTarget != target){
            stickerSpectatingTarget = null;
        }
        lockedTarget = target;
        lockedUnitId = target instanceof Unit u ? u.id : -1;
        lockedPermanentlyLost = !isTargetAlive(target, lockedUnitId);
        Team team = player != null ? player.team() : null;
        lockedLost = lockedPermanentlyLost || !isTargetVisibleToTeam(target, lockedUnitId, team, ForkQoL.enemyHoverInfo);
        stickerPressed = false;
        draggingSticker = false;
        lastDisplayState = null;
    }

    public void clearLock(){
        if(control != null && control.input != null && control.input.spectating != null && control.input.spectating == lockedTarget){
            control.input.spectating = null;
        }
        lockedTarget = null;
        stickerSpectatingTarget = null;
        lockedUnitId = -1;
        lockedPermanentlyLost = false;
        lockedLost = false;
        stickerPressed = false;
        draggingSticker = false;
        stickerCard = null;
        stickerContent = null;
        stickerClickAction = null;
        suppressSelectUntilRelease = false;
        suppressRightUntilRelease = false;
        lastDisplayState = null;
    }

    public boolean tryBeginInfoHold(){
        if(mobile || !state.isGame() || state.isEditor() || ui == null || ui.hudfrag == null || !ui.hudfrag.shown()){
            return false;
        }
        if(draggingSticker || !isLockModifierDown() || Core.scene.hasKeyboard()){
            return false;
        }
        Displayable target = hoveredWorldTarget();
        if(!isLockableTarget(target)){
            return false;
        }
        heldTarget = target;
        heldUnitId = target instanceof Unit u ? u.id : -1;
        lastDisplayState = null;
        return true;
    }

    private void updateInfoHold(){
        if(Core.input == null || !Core.input.keyDown(Binding.select)){
            suppressSelectUntilRelease = false;
        }
        if(Core.input == null || (!Core.input.keyDown(Binding.quickLockInfo) && !Core.input.keyDown(KeyCode.mouseRight))){
            suppressRightUntilRelease = false;
        }
        if(heldTarget == null) return;
        if(!state.isGame() || (ui != null && ui.hudfrag != null && !ui.hudfrag.shown())){
            heldTarget = null;
            heldUnitId = -1;
            lastDisplayState = null;
            return;
        }
        if(isQuickDropModifierDown() && Core.input.keyTap(Binding.quickLockInfo)){
            tryQuickDropInfoHold();
            return;
        }
        if(!Core.input.keyDown(Binding.select)){
            if(ForkQoL.isLeftSidebarActive() && ui != null && ui.sidebarfrag != null && ui.sidebarfrag.isPointOverSidebar(Core.input.mouseX(), Core.input.mouseY()) && isTargetAlive(heldTarget, heldUnitId)){
                ui.sidebarfrag.addWatchlistTarget(heldTarget, heldUnitId);
            }else if(isPointOverInfoBox(Core.input.mouseX(), Core.input.mouseY()) && isTargetAlive(heldTarget, heldUnitId)){
                lockTarget(heldTarget);
            }
            heldTarget = null;
            heldUnitId = -1;
            lastDisplayState = null;
        }
    }

    public static boolean isCameraAwayFrom(float camX, float camY, float shakeX, float shakeY, float targetX, float targetY){
        return Mathf.dst2(camX - shakeX, camY - shakeY, targetX, targetY) > 4f;
    }

    private static boolean isCameraAwayFrom(Building b){
        if(Core.camera == null) return false;
        float shakeX = renderer != null ? renderer.shakeOffsetX() : 0f;
        float shakeY = renderer != null ? renderer.shakeOffsetY() : 0f;
        return isCameraAwayFrom(Core.camera.position.x, Core.camera.position.y, shakeX, shakeY, b.x, b.y);
    }

    private void updateLockedState(){
        Team team = player != null ? player.team() : null;
        if(lockedTarget != null){
            if(!lockedPermanentlyLost && !isTargetAlive(lockedTarget, lockedUnitId)){
                lockedPermanentlyLost = true;
            }
            boolean nowLost = lockedPermanentlyLost || !isTargetVisibleToTeam(lockedTarget, lockedUnitId, team, ForkQoL.enemyHoverInfo);
            if(nowLost != lockedLost){
                lockedLost = nowLost;
                setBarsFrozen(stickerContent, lockedLost);
                if(lockedLost && control != null && control.input != null && control.input.spectating == lockedTarget){
                    control.input.spectating = null;
                }
            }
        }
        if(stickerSpectatingTarget != null){
            boolean inWatchlist = isTargetInteractiveInWatchlist(stickerSpectatingTarget);
            if(stickerSpectatingTarget == lockedTarget || inWatchlist){
                if(!inWatchlist && lockedLost){
                    stickerSpectatingTarget = null;
                }else if(stickerSpectatingTarget instanceof Unit u){
                    if(control == null || control.input == null || control.input.spectating != u){
                        stickerSpectatingTarget = null;
                    }
                }else if(stickerSpectatingTarget instanceof Building b){
                    if(isCameraAwayFrom(b)){
                        stickerSpectatingTarget = null;
                    }
                }
            }else if(stickerSpectatingTarget instanceof Building b){
                if(!canFocusProcessor(b, team, ForkQoL.enemyHoverInfo) || isCameraAwayFrom(b)){
                    stickerSpectatingTarget = null;
                }
            }else{
                stickerSpectatingTarget = null;
            }
        }
    }

    public static void setBarsFrozen(@Nullable Element elem, boolean freeze){
        if(elem == null) return;
        if(elem instanceof Bar bar){
            if(freeze) bar.freeze();
            else bar.unfreeze();
            return;
        }
        if(elem instanceof Group group){
            for(Element child : group.getChildren()){
                setBarsFrozen(child, freeze);
            }
        }
    }

    boolean isPointOverInfoBox(float stageX, float stageY){
        if(topTable == null || !topTable.visible) return false;
        Vec2 local = topTable.stageToLocalCoordinates(Tmp.v2.set(stageX, stageY));
        return local.x >= 0f && local.y >= 0f && local.x <= topTable.getWidth() && local.y <= topTable.getHeight();
    }

    void stopStaleFlow(@Nullable Building target){
        nextFlowBuild = target;
        if(lastFlowBuild != null && lastFlowBuild != target){
            if(lastFlowBuild.flowItems() != null) lastFlowBuild.flowItems().stopFlow();
            if(lastFlowBuild.liquids != null) lastFlowBuild.liquids.stopFlow();
            lastFlowBuild = null;
        }
    }

    public void updateFlowTracking(@Nullable Building target){
        stopStaleFlow(target);
        lastFlowBuild = nextFlowBuild;
        if(nextFlowBuild != null){
            if(nextFlowBuild.flowItems() != null) nextFlowBuild.flowItems().updateFlow();
            if(nextFlowBuild.liquids != null) nextFlowBuild.liquids.updateFlow();
        }
    }

    public Displayable hover(){
        return hover;
    }

    public void rebuild(){
        //category does not change on rebuild anymore, only on new world load
        Group group = toggler.parent;
        int index = toggler.getZIndex();
        toggler.remove();
        build(group);
        toggler.setZIndex(index);
        lastDisplayState = null;
    }

    public void refreshIfBuilt(){
        if(environmentMode && !hasEnvironmentBlocks()){
            environmentMode = false;
        }
        if(control != null && control.input != null && control.input.block != null
            && (!control.input.block.isVisible() || !unlocked(control.input.block))){
            control.input.block = null;
        }
        if(toggler != null && toggler.parent != null){
            rebuild();
        }
    }

    public boolean isEnvironmentMode(){
        return environmentMode;
    }

    public boolean hasEnvironmentBlocks(){
        return !getEnvironmentBlocks().isEmpty();
    }

    public void registerEnvironmentCategoryButton(ImageButton button){
        if(categoryButtonGroup != null && button != null){
            categoryButtonGroup.add(button);
        }
    }

    public void selectEnvironmentMode(){
        if(!hasEnvironmentBlocks()){
            environmentMode = false;
            return;
        }
        if(environmentMode) return;
        if(blockPane != null){
            scrollPositions.put(currentCategory, blockPane.getScrollY());
        }
        environmentMode = true;
        if(control != null && control.input != null && control.input.block != null){
            control.input.block = selectedEnvironmentBlock;
        }
        if(rebuildCategoryAction != null){
            rebuildCategoryAction.run();
        }
    }

    public void toggleEnvironmentMode(){
        if(!hasEnvironmentBlocks()){
            environmentMode = false;
            return;
        }
        if(blockPane != null){
            if(environmentMode){
                environmentScrollY = blockPane.getScrollY();
            }else{
                scrollPositions.put(currentCategory, blockPane.getScrollY());
            }
        }
        environmentMode = !environmentMode;
        if(control != null && control.input != null && control.input.block != null){
            control.input.block = environmentMode ? selectedEnvironmentBlock : getSelectedBlock(currentCategory);
        }
        if(rebuildCategoryAction != null){
            rebuildCategoryAction.run();
        }
    }

    public Seq<Block> getEnvironmentBlocks(){
        return returnEnvArray.selectFrom(content.blocks(), block ->
            ForkQoL.isEnvironmentBlock(block)
                && !(block instanceof AirBlock)
                && block.isVisible()
                && unlocked(block)
        ).sort((b1, b2) -> {
            int o = Integer.compare(ForkQoL.environmentSortOrder(b1), ForkQoL.environmentSortOrder(b2));
            if(o != 0) return o;
            int p = Boolean.compare(!b1.isPlaceable(), !b2.isPlaceable());
            if(p != 0) return p;
            return Integer.compare(b1.id, b2.id);
        });
    }

    boolean updatePick(InputHandler input){
        Tile tile = world.tileWorld(Core.input.mouseWorldX(), Core.input.mouseWorldY());
        if(tile != null && Core.input.keyTap(Binding.pick) && player.isBuilder() && !Core.scene.hasDialog()){ //mouse eyedropper select
            var build = tile.build;

            //can't middle click buildings in fog
            if(build != null && build.inFogTo(player.team())){
                build = null;
            }

            Block tryBlock = build == null ? null : build instanceof ConstructBuild c ? c.current : build.block;
            Object tryConfig = build == null || !build.block.copyConfig ? null : build.config();

            for(BuildPlan req : player.unit().plans()){
                if(!req.breaking && req.block.bounds(req.x, req.y, Tmp.r1).contains(Core.input.mouseWorld())){
                    tryBlock = req.block;
                    tryConfig = req.config;
                    break;
                }
            }

            if(tryBlock == null && state.rules.editor){
                tryBlock =
                    tile.block() != Blocks.air ? tile.block() :
                    tile.overlay() != Blocks.air ? tile.overlay() :
                    tile.floor() != Blocks.air ? tile.floor() : null;
            }

            if(tryBlock != null && build == null && tryConfig == null){
                tryConfig = tryBlock.getConfig(tile);
            }

            if(tryBlock != null && ((tryBlock.isVisible() && unlocked(tryBlock)) || state.rules.editor)){
                input.block = tryBlock;
                tryBlock.lastConfig = tryConfig;
                if(tryBlock.isVisible()){
                    if(ForkQoL.isEnvironmentBlock(tryBlock)){
                        environmentMode = true;
                        selectedEnvironmentBlock = tryBlock;
                        if(rebuildCategoryAction != null){
                            rebuildCategoryAction.run();
                        }
                    }else{
                        environmentMode = false;
                        currentCategory = input.block.category;
                    }
                }
                tryBlock.onPicked(tile);
                return true;
            }
        }
        return false;
    }

    boolean gridUpdate(InputHandler input){
        if(environmentMode){
            environmentScrollY = blockPane.getScrollY();
        }else{
            scrollPositions.put(currentCategory, blockPane.getScrollY());
        }

        if(updatePick(input)){
            return true;
        }

        if(ui.chatfrag.shown() || ui.consolefrag.shown() || Core.scene.hasKeyboard()) return false;

        for(int i = 0; i < blockSelect.length; i++){
            if(Core.input.keyTap(blockSelect[i])){
                if(i <= 9 && ui != null && ui.sidebarfrag != null && ui.sidebarfrag.consumesBlockSelectKey(blockSelect[i].value.key)){
                    continue;
                }
                if(i > 9){ //select block directionally
                    Seq<Block> blocks = environmentMode ? getEnvironmentBlocks() : getUnlockedByCategory(currentCategory);
                    Block currentBlock = environmentMode ? selectedEnvironmentBlock : getSelectedBlock(currentCategory);
                    for(int j = 0; j < blocks.size; j++){
                        if(blocks.get(j) == currentBlock){
                            switch(i){
                                //left
                                case 10 -> j = (j - 1 + blocks.size) % blocks.size;
                                //right
                                case 11 -> j = (j + 1) % blocks.size;
                                //up
                                case 12 -> {
                                    j = (j > 3 ? j - 4 : blocks.size - blocks.size % 4 + j);
                                    j -= (j < blocks.size ? 0 : 4);
                                }
                                //down
                                case 13 -> j = (j < blocks.size - 4 ? j + 4 : j % 4);
                            }
                            input.block = blocks.get(j);
                            if(environmentMode){
                                selectedEnvironmentBlock = input.block;
                            }else{
                                selectedBlocks.put(currentCategory, input.block);
                            }
                            break;
                        }
                    }
                }else if(blockSelectEnd || Time.timeSinceMillis(blockSelectSeqMillis) > 400){ //1st number of combo, select category
                    //select only visible categories
                    if(!getUnlockedByCategory(Category.all[i]).isEmpty()){
                        environmentMode = false;
                        currentCategory = Category.all[i];
                        if(input.block != null){
                            input.block = getSelectedBlock(currentCategory);
                        }
                        blockSelectEnd = false;
                        blockSelectSeq = 0;
                        blockSelectSeqMillis = Time.millis();
                    }
                }else{ //select block
                    if(blockSelectSeq == 0){ //2nd number of combo
                        blockSelectSeq = i + 1;
                    }else{ //3rd number of combo
                        //entering "X,1,0" selects the same block as "X,0"
                        i += (blockSelectSeq - (i != 9 ? 0 : 1)) * 10;
                        blockSelectEnd = true;
                    }
                    Seq<Block> blocks = getByCategory(currentCategory);
                    if(i >= blocks.size || !unlocked(blocks.get(i))) return true;
                    input.block = (i < blocks.size) ? blocks.get(i) : null;
                    selectedBlocks.put(currentCategory, input.block);
                    blockSelectSeqMillis = Time.millis();
                }
                return true;
            }
        }

        if(Core.input.keyTap(Binding.categoryPrev)){
            environmentMode = false;
            int i = 0;
            do{
                currentCategory = currentCategory.prev();
                i ++;
            }while(categoryEmpty[currentCategory.ordinal()] && i < categoryEmpty.length);
            input.block = getSelectedBlock(currentCategory);
            return true;
        }

        if(Core.input.keyTap(Binding.categoryNext)){
            environmentMode = false;
            int i = 0;
            do{
                currentCategory = currentCategory.next();
                i ++;
            }while(categoryEmpty[currentCategory.ordinal()] && i < categoryEmpty.length);
            input.block = getSelectedBlock(currentCategory);
            return true;
        }

        if(Core.input.keyTap(Binding.blockInfo)){
            if(hovered() instanceof Unit unit && unit.type.unlockedNow()){
                ui.content.show(unit.type());
            }else{
                var build = world.buildWorld(Core.input.mouseWorld().x, Core.input.mouseWorld().y);
                Block hovering = build == null ? null : build instanceof ConstructBuild c ? c.current : build.block;
                Block displayBlock = menuHoverBlock != null ? menuHoverBlock : input.block != null ? input.block : hovering;
                if(displayBlock != null && (displayBlock.unlockedNow() || ForkQoL.isHiddenSandboxBlock(displayBlock))){
                    ui.content.show(displayBlock);
                    Events.fire(new BlockInfoEvent());
                }
            }
        }

        return false;
    }

    public boolean isPlacementRoot(@Nullable Element element){
        return element != null && element == toggler;
    }

    public void build(Group parent){
        parent.fill(full -> {
            toggler = full;
            full.name = "placement";
            full.bottom().right().visible(() -> ui.hudfrag.shown());

            full.table(frame -> {

                lastRevealedCount = (state != null && state.rules != null) ? state.rules.revealedBlocks.size : 0;

                //rebuilds the category table with the correct recipes
                Runnable rebuildCategory = () -> {
                    blockTable.clear();
                    blockTable.top().margin(5);

                    if(environmentMode && !hasEnvironmentBlocks()){
                        environmentMode = false;
                    }

                    int index = 0;

                    ButtonGroup<ImageButton> group = new ButtonGroup<>();
                    group.setMinCheckCount(0);

                    Seq<Block> activeBlocks = environmentMode ? getEnvironmentBlocks() : getUnlockedByCategory(currentCategory);
                    for(Block block : activeBlocks){
                        if(!unlocked(block)) continue;
                        if(index++ % rowWidth == 0){
                            blockTable.row();
                        }

                        ImageButton button = blockTable.button(new TextureRegionDrawable(block.uiIcon), Styles.selecti, () -> {
                            if(unlocked(block)){
                                if((Core.input.keyDown(KeyCode.shiftLeft) || Core.input.keyDown(KeyCode.controlLeft)) && Fonts.getUnicode(block.name) != 0){
                                    Core.app.setClipboardText((char)Fonts.getUnicode(block.name) + "");
                                    ui.showInfoFade("@copied");
                                }else{
                                    control.input.block = control.input.block == block ? null : block;
                                    if(environmentMode){
                                        selectedEnvironmentBlock = control.input.block;
                                    }else{
                                        selectedBlocks.put(currentCategory, control.input.block);
                                    }
                                }
                            }
                        }).size(46f).group(group).name("block-" + block.name).get();
                        button.resizeImage(iconMed);

                        button.update(() -> { //color unplacable things gray
                            Building core = player.core();
                            Color color = (state.rules.isInfiniteResources(player.team()) || (core != null && (core.items.has(block.requirements, state.rules.buildCostMultiplier) || state.rules.infiniteResources))) && player.isBuilder() ? Color.white : Color.gray;
                            button.forEach(elem -> elem.setColor(color));
                            button.setChecked(control.input.block == block);

                            if(!block.isPlaceable()){
                                button.forEach(elem -> elem.setColor(Color.darkGray));
                            }
                        });

                        button.hovered(() -> menuHoverBlock = block);
                        button.exited(() -> {
                            if(menuHoverBlock == block){
                                menuHoverBlock = null;
                            }
                        });
                    }
                    //add missing elements to even out table size
                    if(index < 4){
                        for(int i = 0; i < 4-index; i++){
                            blockTable.add().size(46f);
                        }
                    }
                    blockTable.act(0f);
                    float targetScroll = environmentMode ? environmentScrollY : scrollPositions.get(currentCategory, 0);
                    blockPane.setScrollYForce(targetScroll);
                    Core.app.post(() -> {
                        blockPane.setScrollYForce(targetScroll);
                        blockPane.act(0f);
                        blockPane.layout();
                    });
                };
                rebuildCategoryAction = rebuildCategory;

                //top table with hover info (2-part recessed backing + draggable sticker when locked)
                topTable = new InfoBackingTable();
                frame.add(topTable).colspan(3).fillX().visible(this::hasInfoBox).touchable(Touchable.enabled).with(top -> {
                    top.add(new Table()).growX().update(contentRoot -> {
                        boolean isHeld = heldTarget != null;
                        boolean lockedMode = !isHeld && lockedTarget != null;

                        Displayable hovered = (isHeld || lockedMode) ? null : hover;
                        Block displayBlock = (isHeld || lockedMode) ? null : (menuHoverBlock != null ? menuHoverBlock : control.input.block);
                        Object displayState = isHeld ? heldTarget : lockedMode ? lockedTarget : (displayBlock != null ? displayBlock : hovered);
                        boolean isHovered = !isHeld && !lockedMode && displayBlock == null;

                        //refresh only when the mode, hover state, team, or displayed target changes
                        if(wasHeld == isHeld && wasLockedMode == lockedMode && wasHovered == isHovered && lastDisplayState == displayState && lastTeam == player.team() && lastEnemyHoverInfo == ForkQoL.enemyHoverInfo) return;

                        contentRoot.clear();
                        ((InfoBackingTable)topTable).setLockedMargins(lockedMode || isHeld);
                        contentRoot.top().left().margin((lockedMode || isHeld) ? 0 : 5);
                        stickerCard = null;
                        stickerContent = null;

                        lastDisplayState = displayState;
                        wasHeld = isHeld;
                        wasLockedMode = lockedMode;
                        wasHovered = isHovered;
                        lastTeam = player.team();
                        lastEnemyHoverInfo = ForkQoL.enemyHoverInfo;

                        if(isHeld){
                            contentRoot.add().growX().height(72f);
                        }else if(lockedMode){
                            StickerCardTable card = new StickerCardTable();
                            Table inner = new Table(){
                                @Override
                                public void act(float delta){
                                    if(!lockedLost){
                                        super.act(delta);
                                    }
                                }
                            };
                            inner.top().left().margin(5);
                            if(isTargetAlive(lockedTarget, lockedUnitId)){
                                lockedTarget.display(inner);
                                if(lockedLost){
                                    setBarsFrozen(inner, true);
                                }
                            }
                            card.add(inner).growX();
                            stickerCard = card;
                            stickerContent = inner;
                            contentRoot.add(card).growX().pad(0f);
                        }else if(displayBlock != null){

                            contentRoot.table(header -> {
                                String keyCombo = "";
                                if(!mobile && !environmentMode){
                                    Seq<Block> blocks = getByCategory(currentCategory);
                                    for(int i = 0; i < blocks.size; i++){
                                        if(blocks.get(i) == displayBlock && (i + 1) / 10 - 1 < blockSelect.length){
                                            keyCombo = Core.bundle.format("placement.blockselectkeys", blockSelect[currentCategory.ordinal()].value.key.toString())
                                                + (i < 10 ? "" : blockSelect[(i + 1) / 10 - 1].value.key.toString() + ",")
                                                + blockSelect[i % 10].value.key.toString() + "]";
                                            break;
                                        }
                                    }
                                }
                                String keyComboFinal = keyCombo;
                                header.left();
                                header.add(new Image(displayBlock.uiIcon)).scaling(Scaling.fit).size(8 * 4);
                                header.labelWrap(() -> !unlocked(displayBlock) ? Core.bundle.get("block.unknown") : displayBlock.localizedName + keyComboFinal)
                                .left().width(190f).padLeft(5);
                                header.add().growX();
                                if(unlocked(displayBlock)){
                                    header.button("?", Styles.flatBordert, () -> {
                                        ui.content.show(displayBlock);
                                        Events.fire(new BlockInfoEvent());
                                    }).size(8 * 5).padTop(-5).padRight(-5).right().grow().name("blockinfo");
                                }
                            }).growX().left();
                            contentRoot.row();
                            //add requirement table
                            contentRoot.table(req -> {
                                req.top().left();

                                for(ItemStack stack : displayBlock.requirements){
                                    req.table(line -> {
                                        line.left();
                                        line.image(stack.item.uiIcon).size(8 * 2);
                                        line.add(stack.item.localizedName).maxWidth(140f).fillX().color(Color.lightGray).padLeft(2).left().get().setEllipsis(true);
                                        line.label(() -> {
                                            Building core = player.core();
                                            int stackamount = Math.round(stack.amount * state.rules.buildCostMultiplier);
                                            if(core == null || state.rules.isInfiniteResources(player.team())) return "*/" + stackamount;

                                            int amount = core.items.get(stack.item);
                                            String color = (amount < stackamount / 2f ? "[scarlet]" : amount < stackamount ? "[accent]" : "[white]");

                                            return color + UI.formatAmount(amount) + "[white]/" + stackamount;
                                        }).padLeft(5).wrap(true); //TODO: in practice wrapping does nothing and items will go offscreen, is this fine?
                                    }).left();
                                    req.row();
                                }
                            }).growX().left().margin(3);

                            contentRoot.row();
                            contentRoot.collapser(b -> {
                                b.left();
                                b.marginTop(2f);
                                b.image(Icon.cancel).padRight(2).color(Color.scarlet);
                                b.label(() -> {
                                    var reason = getUnplaceableReason(displayBlock);
                                    return reason == null ? "" : reason;
                                }).width(190f).wrap();
                            }, () -> getUnplaceableReason(displayBlock) != null).left();

                        }else if(hovered != null){
                            //show hovered item, whatever that may be
                            hovered.display(contentRoot);
                        }
                    });
                }).row();

                frame.image().color(Pal.gray).colspan(3).height(4).growX().row();

                blockCatTable = new Table();
                commandTable = new Table(Tex.pane2);
                mainStack = new Stack();

                mainStack.update(() -> {
                    if(control.input.commandMode != wasCommandMode){
                        mainStack.clearChildren();
                        mainStack.addChild(control.input.commandMode ? commandTable : blockCatTable);

                        //hacky, but forces command table to be same width as blocks
                        if(control.input.commandMode){
                            commandTable.getCells().peek().width(blockCatTable.getWidth() / Scl.scl(1f));
                        }

                        wasCommandMode = control.input.commandMode;
                    }
                });

                frame.add(mainStack).colspan(3).fill();

                frame.row();

                //for better inset visuals at the bottom
                frame.rect((x, y, w, h) -> {
                    if(Core.scene.marginBottom > 0){
                        Tex.paneLeft.draw(x, 0, w, y);
                    }
                }).colspan(3).fillX().row();

                //commandTable: commanded units
                {
                    commandTable.touchable = Touchable.enabled;
                    commandTable.add(Core.bundle.get("commandmode.name")).fill().center().labelAlign(Align.center).row();
                    commandTable.image().color(Pal.accent).growX().pad(20f).padTop(0f).padBottom(4f).row();
                    commandTable.table(u -> {

                        Bits activeCommands = new Bits(content.unitCommands().size);
                        Bits activeStances = new Bits(content.unitStances().size);

                        Bits availableCommands = new Bits(content.unitCommands().size);
                        Bits availableStances = new Bits(content.unitStances().size);
                        Bits activeTypes = new Bits(content.units().size), prevActiveTypes = new Bits(content.units().size);

                        u.left();
                        Bits usedCommands = new Bits(content.unitCommands().size);
                        var commands = new Seq<UnitCommand>();

                        Bits usedStances = new Bits(content.unitStances().size);
                        var stances = new Seq<UnitStance>();
                        var stancesOut = new Seq<UnitStance>();

                        int[][] countBox = new int[1][0];

                        rebuildCommand = () -> {
                            if(countBox[0].length != content.units().size) countBox[0] = new int[content.units().size];
                            int[] counts = countBox[0];

                            u.clearChildren();
                            var units = control.input.selectedUnits;
                            if(units.size > 0){
                                usedCommands.clear();
                                usedStances.clear();
                                commands.clear();
                                stances.clear();
                                Arrays.fill(counts, 0);

                                for(var unit : units){
                                    counts[unit.type.id] ++;

                                    stancesOut.clear();
                                    unit.type.getUnitStances(unit, stancesOut);

                                    for(var stance : stancesOut){
                                        if(!usedStances.get(stance.id)){
                                            stances.add(stance);
                                            usedStances.set(stance.id);
                                        }
                                    }
                                }

                                Table unitlist = u.table().growX().left().get();
                                unitlist.left();

                                int col = 0;
                                for(int i = 0; i < counts.length; i++){
                                    int fi = i;
                                    if(counts[i] > 0){
                                        var type = content.unit(i);
                                        unitlist.add(StatValues.stack(type, counts[i])).pad(4).with(b -> {
                                            b.clearListeners();
                                            b.addListener(Tooltips.getInstance().create(type.localizedName, false));

                                            Label amountLabel = b.find("stack amount");
                                            if(amountLabel != null){
                                                amountLabel.setText(() -> counts[fi] + "");
                                            }

                                            var listener = new ClickListener();

                                            //left click -> select
                                            b.clicked(KeyCode.mouseLeft, () -> {
                                                control.input.selectedUnits.removeAll(unit -> unit.type != type);
                                                Events.fire(Trigger.unitCommandChange);
                                            });
                                            //right click -> remove
                                            b.clicked(KeyCode.mouseRight, () -> {
                                                control.input.selectedUnits.removeAll(unit -> unit.type == type);
                                                Events.fire(Trigger.unitCommandChange);
                                            });

                                            b.addListener(listener);
                                            b.addListener(new HandCursorListener());
                                            //gray on hover
                                            b.update(() -> ((Group)b.getChildren().first()).getChildren().first().setColor(listener.isOver() ? Color.lightGray : Color.white));
                                        });

                                        if(++col % 7 == 0){
                                            unitlist.row();
                                        }

                                        for(var command : type.commands){
                                            if(!usedCommands.get(command.id)){
                                                commands.add(command);
                                                usedCommands.set(command.id);
                                            }
                                        }
                                    }
                                }

                                //list commands
                                if(commands.size > 1){
                                    u.row();

                                    u.table(coms -> {
                                        coms.left();
                                        int scol = 0;
                                        for(var command : commands){
                                            coms.button(Icon.icons.get(command.icon, Icon.cancel), Styles.clearNoneTogglei, () -> {
                                                InputHandler.setUnitCommandChunked(units.mapInt(un -> un.id, un -> un.type.allowCommand(un, command)), command);
                                            }).checked(i -> activeCommands.get(command.id)).size(50f).tooltip(command.localized(), true);

                                            if(++scol % 6 == 0) coms.row();
                                        }

                                    }).fillX().padTop(4f).left();
                                }

                                //list stances
                                if(stances.size > 1){
                                    u.row();

                                    if(commands.size > 1){
                                        u.add(new Image(Tex.whiteui)).height(3f).color(Pal.gray).pad(7f).growX().row();
                                    }

                                    u.table(coms -> {
                                        coms.left();
                                        int scol = 0;
                                        for(var stance : stances){

                                            coms.button(stance.getIcon(), Styles.clearNoneTogglei, () -> {
                                                InputHandler.setUnitStanceChunked(units.mapInt(un -> un.id, un -> un.type.allowStance(un, stance)), stance, !activeStances.get(stance.id));
                                            }).checked(i -> activeStances.get(stance.id)).size(50f).tooltip(stance.localized(), true);

                                            if(++scol % 6 == 0) coms.row();
                                        }
                                    }).fillX().padTop(4f).left();
                                }
                            }else{
                                u.add(Core.bundle.get("commandmode.nounits")).color(Color.lightGray).growX().center().labelAlign(Align.center).pad(6);
                            }
                        };

                        u.update(() -> {
                            {
                                if(countBox[0].length != content.units().size) countBox[0] = new int[content.units().size];
                                int[] counts = countBox[0];
                                activeCommands.clear();
                                activeStances.clear();
                                availableCommands.clear();
                                availableStances.clear();
                                activeTypes.clear();

                                Arrays.fill(counts, 0);

                                //find the command that all units have, or null if they do not share one
                                for(var unit : control.input.selectedUnits){
                                    if(unit.controller() instanceof CommandAI cmd){
                                        activeCommands.set(cmd.command.id);
                                        activeStances.set(cmd.stances);
                                    }

                                    counts[unit.type.id] ++;

                                    activeTypes.set(unit.type.id);

                                    stancesOut.clear();
                                    unit.type.getUnitStances(unit, stancesOut);

                                    for(var stance : stancesOut){
                                        availableStances.set(stance.id);
                                    }

                                    for(var command : unit.type.commands){
                                        availableCommands.set(command.id);
                                    }
                                }

                                if(!usedCommands.equals(availableCommands) || !usedStances.equals(availableStances) || !prevActiveTypes.equals(activeTypes)){
                                    rebuildCommand.run();
                                    prevActiveTypes.set(activeTypes);
                                }

                                //not a huge fan of running input logic here, but it's convenient as the stance arrays are all here...
                                for(UnitStance stance : stances){
                                    //first stance must always be the stop stance
                                    if(stance.keybind != null && Core.input.keyTap(stance.keybind)){
                                        InputHandler.setUnitStanceChunked(control.input.selectedUnits.mapInt(un -> un.id, un -> un.type.allowStance(un, stance)), stance, !activeStances.get(stance.id));
                                    }
                                }

                                for(UnitCommand command : commands){
                                    //first stance must always be the stop stance
                                    if(command.keybind != null && Core.input.keyTap(command.keybind)){
                                        InputHandler.setUnitCommandChunked(control.input.selectedUnits.mapInt(un -> un.id, un -> un.type.allowCommand(un, command)), command);
                                    }
                                }
                            }
                        });
                        rebuildCommand.run();
                    }).grow();
                }

                //blockCatTable: all blocks | all categories
                {
                    categoryButtonGroup = new ButtonGroup<>();
                    categoryButtonGroup.setMinCheckCount(0);
                    categoryButtonGroup.setMaxCheckCount(1);

                    blockCatTable.table(Tex.pane2, blocksSelect -> {
                        blocksSelect.margin(4).marginTop(0);
                        blockPane = blocksSelect.pane(blocks -> blockTable = blocks).height(194f).update(pane -> {
                            if(pane.hasScroll()){
                                Element result = Core.scene.getHoverElement();
                                if(result == null || !result.isDescendantOf(pane)){
                                    Core.scene.setScrollFocus(null);
                                }
                            }
                        }).grow().get();
                        blockPane.setStyle(Styles.smallPane);
                        blocksSelect.row();
                        blocksSelect.table(t -> {
                            t.image().color(Pal.gray).height(4f).colspan(5).growX();
                            t.row();
                            control.input.buildPlacementUI(t);
                        }).name("inputTable").growX();
                    }).growX().fillY().bottom().touchable(Touchable.enabled);
                    blockCatTable.table(categories -> {
                        categories.bottom();
                        categories.add(new Image(Styles.black6){
                            @Override
                            public void draw(){
                                if(height <= Scl.scl(3f)) return;
                                getDrawable().draw(x, y, width, height - Scl.scl(3f));
                            }
                        }).colspan(2).growX().growY().padTop(-3f).row();
                        categories.defaults().size(50f);

                        //update category empty values
                        for(Category cat : Category.all){
                            Seq<Block> blocks = getUnlockedByCategory(cat);
                            categoryEmpty[cat.ordinal()] = blocks.isEmpty();
                        }

                        boolean needsAssign = categoryEmpty[currentCategory.ordinal()];

                        int f = 0;
                        for(Category cat : getCategories()){
                            if(f++ % 2 == 0) categories.row();

                            if(categoryEmpty[cat.ordinal()]){
                                categories.image(Styles.black6);
                                continue;
                            }

                            if(needsAssign){
                                currentCategory = cat;
                                needsAssign = false;
                            }

                            categories.button(ui.getIcon(cat.name()), Styles.clearTogglei, () -> {
                                environmentMode = false;
                                currentCategory = cat;
                                if(control.input.block != null){
                                    control.input.block = getSelectedBlock(currentCategory);
                                }
                                rebuildCategory.run();
                            }).group(categoryButtonGroup).update(i -> i.setChecked(!environmentMode && currentCategory == cat)).name("category-" + cat.name());
                        }
                    }).fillY().bottom().touchable(Touchable.enabled);
                }

                mainStack.add(blockCatTable);

                rebuildCategory.run();
                frame.update(() -> {
                    int revCount = (state != null && state.rules != null) ? state.rules.revealedBlocks.size : 0;
                    if(revCount != lastRevealedCount){
                        lastRevealedCount = revCount;
                        refreshIfBuilt();
                        return;
                    }
                    if(!control.input.commandMode && gridUpdate(control.input)){
                        rebuildCategory.run();
                    }
                });
            });

            dragOverlay = new Element(){
                {
                    touchable = Touchable.disabled;
                    setFillParent(true);
                }

                @Override
                public void draw(){
                    if(heldTarget != null){
                        TextureRegion icon = targetIcon(heldTarget);
                        if(icon != null){
                            float pulse = 0.5f + 0.5f * Mathf.sin(Time.globalTime * 0.25f);
                            boolean over = isPointOverInfoBox(Core.input.mouseX(), Core.input.mouseY())
                                || (ForkQoL.isLeftSidebarActive() && ui != null && ui.sidebarfrag != null && ui.sidebarfrag.isPointOverSidebar(Core.input.mouseX(), Core.input.mouseY()));
                            float mx = Core.input.mouseX(), my = Core.input.mouseY();
                            float size = Scl.scl(40f) * (over ? 1.12f : 1f);
                            Draw.color(1f, 1f, 1f, 0.65f + 0.35f * pulse);
                            Draw.mixcol(Pal.accent, 0.25f + 0.35f * pulse);
                            Draw.rect(icon, mx, my, size, size);
                            Draw.mixcol();

                            float scale = over ? 1.08f : 1f;
                            float pad = Scl.scl(13f) * scale;
                            float boxSize = size + pad * 2f;
                            float bx = mx - boxSize * 0.5f, by = my - boxSize * 0.5f;
                            float stroke = Scl.scl(3.5f) * scale;
                            float plusArm = Scl.scl(6.5f) * scale;
                            float cornerGap = heldStickerCornerGap(plusArm, Scl.scl(6f) * scale);
                            float px = bx + stroke * 0.5f;
                            float py = by + boxSize - stroke * 0.5f;
                            float dashLen = Scl.scl(10f) * scale, gapLen = Scl.scl(7f) * scale;

                            Draw.color(Color.white, over ? 1f : 0.92f);
                            drawOpenTopLeftDashedRect(bx, by, boxSize, boxSize, cornerGap, stroke, dashLen, gapLen);
                            drawPlusIcon(px, py, plusArm, stroke);
                            Draw.reset();
                        }
                    }else if(draggingSticker && stickerCard != null && lockedTarget != null){
                        Vec2 origin = stickerCard.localToStageCoordinates(Tmp.v1.set(0f, 0f));
                        float dx = stickerDragStageX - stickerPressStageX;
                        float dy = stickerDragStageY - stickerPressStageY;
                        boolean inside = isPointOverInfoBox(stickerDragStageX, stickerDragStageY)
                            || (ForkQoL.isLeftSidebarActive() && ui != null && ui.sidebarfrag != null && ui.sidebarfrag.isPointOverSidebar(stickerDragStageX, stickerDragStageY));
                        stickerCard.drawFloating(origin.x + dx, origin.y + dy, inside ? 1f : 0.62f);
                    }
                }
            };
            full.addChild(dragOverlay);
        });
    }

    private static final float
        backingGapTop = 7f,
        backingGapLeft = 7f,
        backingGapBottom = 3f,
        backingGapRight = 7f;
    public static final float stickerChamferCut = 5.5f;

    public static void fillChamferedRect(float x, float y, float w, float h, float cut){
        if(w <= 0f || h <= 0f) return;
        float c = Math.min(Math.max(0f, cut), Math.min(w, h));
        Fill.crect(x, y, w, h - c);
        Fill.crect(x + c, y + h - c, w - c, c);
        if(c > 0f){
            Fill.tri(x, y + h - c, x + c, y + h - c, x + c, y + h);
        }
    }

    public static float heldStickerCornerGap(float plusArm, float pad){
        return plusArm + pad;
    }

    private static void drawPlusIcon(float cx, float cy, float armLen, float thickness){
        Fill.rect(cx, cy, armLen * 2f, thickness);
        Fill.rect(cx, cy, thickness, armLen * 2f);
    }

    private static void drawAxisAlignedDash(float ax, float ay, float bx, float by, float stroke){
        float half = stroke * 0.5f;
        if(Math.abs(by - ay) < 0.001f){
            Fill.crect(Math.min(ax, bx), ay - half, Math.abs(bx - ax), stroke);
        }else{
            Fill.crect(ax - half, Math.min(ay, by), stroke, Math.abs(by - ay));
        }
    }

    private static void drawFittedDashedSegment(float ax, float ay, float bx, float by, float stroke, float targetDash, float targetGap){
        float dx = bx - ax, dy = by - ay;
        float len = Mathf.len(dx, dy);
        if(len <= 0.001f) return;
        if(len <= targetDash + targetGap * 0.5f){
            drawAxisAlignedDash(ax, ay, bx, by, stroke);
            return;
        }
        int count = Math.max(2, (int)Math.floor((len + targetGap) / (targetDash + targetGap)));
        float dash = targetDash;
        float gap = (len - count * dash) / (count - 1);
        if(gap < targetGap * 0.5f){
            float totalUnits = count * targetDash + (count - 1) * targetGap;
            float s = len / totalUnits;
            dash = targetDash * s;
            gap = targetGap * s;
        }
        float nx = dx / len, ny = dy / len;
        float step = dash + gap;
        for(int i = 0; i < count; i++){
            float start = i * step;
            float end = (i == count - 1) ? len : (start + dash);
            drawAxisAlignedDash(ax + nx * start, ay + ny * start, ax + nx * end, ay + ny * end, stroke);
        }
    }

    private static void drawOpenTopLeftDashedRect(float x, float y, float w, float h, float cornerGap, float stroke, float dashLen, float gapLen){
        if(w <= stroke || h <= stroke) return;
        float half = stroke * 0.5f;
        float x0 = x + half, y0 = y + half, x1 = x + w - half, y1 = y + h - half;
        float gap = Math.min(Math.max(0f, cornerGap), Math.min(w - stroke, h - stroke));

        // Top edge: from right of '+' flush to right outer corner
        drawFittedDashedSegment(x0 + gap, y1, x + w, y1, stroke, dashLen, gapLen);
        // Right edge: flush from top outer corner to bottom outer corner
        drawFittedDashedSegment(x1, y + h, x1, y, stroke, dashLen, gapLen);
        // Bottom edge: flush from right outer corner to left outer corner
        drawFittedDashedSegment(x + w, y0, x, y0, stroke, dashLen, gapLen);
        // Left edge: flush from bottom outer corner to below '+'
        drawFittedDashedSegment(x0, y, x0, y1 - gap, stroke, dashLen, gapLen);
    }

    public static void drawChamferedDashedOutline(float x, float y, float w, float h, float cut, float stroke, float dashLen, float gapLen){
        if(w <= stroke || h <= stroke) return;
        float half = stroke * 0.5f;
        float x0 = x + half, y0 = y + half, x1 = x + w - half, y1 = y + h - half;
        float c = Math.min(Math.max(0f, cut), Math.min(x1 - x0, y1 - y0));
        Lines.stroke(stroke);

        float[] px = {x0, x1, x1, x0 + c, x0, x0};
        float[] py = {y0, y0, y1, y1, y1 - c, y0};
        float cycle = dashLen + gapLen;
        float phase = 0f;

        for(int i = 0; i < 5; i++){
            float ax = px[i], ay = py[i], bx = px[i + 1], by = py[i + 1];
            float dx = bx - ax, dy = by - ay;
            float segLen = Mathf.len(dx, dy);
            if(segLen <= 0.001f) continue;
            float nx = dx / segLen, ny = dy / segLen;
            float pos = 0f;
            while(pos < segLen){
                float inCycle = phase % cycle;
                if(inCycle < dashLen){
                    float step = Math.min(dashLen - inCycle, segLen - pos);
                    Lines.line(ax + nx * pos, ay + ny * pos, ax + nx * (pos + step), ay + ny * (pos + step), false);
                    pos += step;
                    phase += step;
                }else{
                    float step = Math.min(cycle - inCycle, segLen - pos);
                    pos += step;
                    phase += step;
                }
            }
        }
    }

    class InfoBackingTable extends Table{
        InfoBackingTable(){
            super(Tex.buttonEdge2);
        }

        void setLockedMargins(boolean locked){
            if(locked){
                margin(backingGapTop, backingGapLeft, backingGapBottom, backingGapRight);
            }else{
                margin(Float.NEGATIVE_INFINITY);
            }
            invalidateHierarchy();
        }

        @Override
        protected void drawBackground(float x, float y){
            boolean holdingMode = heldTarget != null;
            boolean dropGlow = holdingMode && isPointOverInfoBox(Core.input.mouseX(), Core.input.mouseY());

            if(holdingMode){
                Draw.mixcol(Pal.accent, dropGlow ? 0.30f : 0.12f);
                super.drawBackground(x, y);
                Draw.mixcol();
            }else if(draggingSticker && lockedTarget != null && !isPointOverInfoBox(stickerDragStageX, stickerDragStageY)){
                Draw.mixcol(Color.scarlet, 0.35f);
                super.drawBackground(x, y);
                Draw.mixcol();
            }else{
                super.drawBackground(x, y);
            }
        }

        @Override
        public void draw(){
            super.draw();

            if(heldTarget != null){
                boolean dropGlow = isPointOverInfoBox(Core.input.mouseX(), Core.input.mouseY());
                float pulse = 0.5f + 0.5f * Mathf.sin(Time.globalTime * 0.25f);

                float ml = Scl.scl(backingGapLeft), mr = Scl.scl(backingGapRight);
                float mt = Scl.scl(backingGapTop), mb = Scl.scl(backingGapBottom);
                float sx = x + ml, sy = y + mb, sw = width - ml - mr, sh = height - mt - mb;

                Draw.color(Color.lightGray, dropGlow ? (0.75f + 0.15f * pulse) : 0.50f);
                drawChamferedDashedOutline(sx, sy, sw, sh, Scl.scl(stickerChamferCut), Scl.scl(2f), Scl.scl(8f), Scl.scl(5f));

                float cx = sx + sw / 2f, cy = sy + sh / 2f;
                float iconSize = Scl.scl(26f) * (dropGlow ? (1.06f + 0.06f * pulse) : 1f);
                Draw.color(0f, 0f, 0f, dropGlow ? 0.55f : 0.35f);
                Fill.circle(cx, cy, iconSize * 0.72f);
                Draw.color(dropGlow ? Pal.accent : Color.lightGray, dropGlow ? 0.95f : 0.70f);
                Icon.download.draw(cx - iconSize / 2f, cy - iconSize / 2f, iconSize, iconSize);
                Draw.reset();
            }
        }
    }

    class StickerCardTable extends Table{
        StickerCardTable(){
            margin(8f, 8f, 10f, 8f);
            touchable = Touchable.enabled;
            addCaptureListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseLeft && pointer == 0){
                        stickerClickAction = null;
                    }
                    return false;
                }
            });
            addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseLeft && pointer == 0){
                        stickerPressed = true;
                        draggingSticker = false;
                        stickerPressStageX = stickerDragStageX = Core.input.mouseX();
                        stickerPressStageY = stickerDragStageY = Core.input.mouseY();
                        event.stop();
                        return true;
                    }
                    return false;
                }

                @Override
                public void touchDragged(InputEvent event, float x, float y, int pointer){
                    if(!stickerPressed || pointer != 0) return;
                    stickerDragStageX = Core.input.mouseX();
                    stickerDragStageY = Core.input.mouseY();
                    if(!draggingSticker && Mathf.dst(stickerDragStageX, stickerDragStageY, stickerPressStageX, stickerPressStageY) >= Scl.scl(8f)){
                        draggingSticker = true;
                    }
                }

                @Override
                public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(!stickerPressed || pointer != 0) return;
                    if(draggingSticker){
                        float mx = Core.input.mouseX(), my = Core.input.mouseY();
                        if(ForkQoL.isLeftSidebarActive() && ui != null && ui.sidebarfrag != null
                            && ui.sidebarfrag.isPointOverSidebar(mx, my)
                            && isTargetAlive(lockedTarget, lockedUnitId)){
                            Displayable movedTarget = lockedTarget;
                            int movedUnitId = lockedUnitId;
                            clearLock();
                            ui.sidebarfrag.addWatchlistTarget(movedTarget, movedUnitId);
                        }else if(!isPointOverInfoBox(mx, my)){
                            clearLock();
                        }
                    }else if(stickerClickAction != null){
                        stickerClickAction.run();
                    }
                    stickerClickAction = null;
                    stickerPressed = false;
                    draggingSticker = false;
                }
            });
        }

        @Override
        public void draw(){
            if(draggingSticker) return;
            drawCardInternal(color.a * parentAlpha);
        }

        void drawFloating(float stageX, float stageY, float alpha){
            float oldX = x, oldY = y, oldA = color.a;
            x = stageX;
            y = stageY;
            color.a = alpha;
            try{
                drawCardInternal(alpha);
            }finally{
                x = oldX;
                y = oldY;
                color.a = oldA;
            }
        }

        private void drawCardInternal(float alpha){
            Shader gs = lockedLost ? getGrayscaleShader() : null;
            if(gs != null){
                Draw.flush();
                Draw.shader(gs);
            }
            try{
                float cut = Scl.scl(stickerChamferCut);
                Draw.color(0f, 0f, 0f, 0.72f * alpha);
                fillChamferedRect(x, y, width, height, cut);
                Draw.reset();

                super.draw();

                Draw.color(Pal.accent, (lockedLost ? 0.65f : 0.95f) * alpha);
                drawChamferedDashedOutline(x, y, width, height, cut, Scl.scl(2.2f), Scl.scl(8f), Scl.scl(5f));
                Draw.reset();
            }finally{
                if(gs != null){
                    Draw.flush();
                    Draw.shader();
                }
            }
        }
    }

    @Nullable String getUnplaceableReason(Block block){
        if(block == null) return null;
        if(!player.isBuilder()) return "@unit.nobuild";
        if(state.isEditor()) return null; //always placeable in editor as long as there's a builder
        if(!block.supportsEnv(state.rules.env) && !ForkQoL.isHiddenSandboxBlock(block)) return "@unsupported.environment";
        if(block.isBanned()) return "@banned";
        if(block.isOverPlacementLimit(player.team())) return Core.bundle.format("block.limit", state.rules.blockLimits.get(block));
        return null;
    }

    Seq<Category> getCategories(){
        return returnCatArray.clear().addAll(Category.all).sort((c1, c2) -> Boolean.compare(categoryEmpty[c1.ordinal()], categoryEmpty[c2.ordinal()]));
    }

    Seq<Block> getByCategory(Category cat){
        return returnArray.selectFrom(content.blocks(), block -> block.category == cat && !ForkQoL.isEnvironmentBlock(block) && block.isVisible() && (block.environmentBuildable() || ForkQoL.isHiddenSandboxBlock(block)));
    }

    public Seq<Block> getUnlockedByCategory(Category cat){
        return returnArray2.selectFrom(content.blocks(), block -> block.category == cat && !ForkQoL.isEnvironmentBlock(block) && block.isVisible() && unlocked(block)).sort((b1, b2) -> Boolean.compare(!b1.isPlaceable(), !b2.isPlaceable()));
    }

    Block getSelectedBlock(Category cat){
        return selectedBlocks.get(cat, () -> getByCategory(cat).find(this::unlocked));
    }

    boolean unlocked(Block block){
        if(ForkQoL.isHiddenSandboxBlock(block)){
            return block.placeablePlayer;
        }
        return block.unlockedNowHost() && block.placeablePlayer && block.environmentBuildable() &&
            block.supportsEnv(state.rules.env);
    }

    boolean hasInfoBox(){
        updateInfoHold();
        updateLockedState();
        hover = (heldTarget == null && (lockedTarget == null || draggingSticker)) ? hovered() : null;
        stopStaleFlow(currentFlowTarget());
        boolean shown = heldTarget != null || lockedTarget != null || control.input.block != null || menuHoverBlock != null || hover != null;
        if(!shown){
            lastDisplayState = null;
        }
        return shown;
    }

    public @Nullable Displayable hoveredWorldTarget(){
        return hoveredWorldTarget(Core.input.mouseWorldX(), Core.input.mouseWorldY());
    }

    public @Nullable Displayable hoveredWorldTarget(float worldX, float worldY){
        //check for a unit (prioritize friendly units over enemy units when overlapping)
        Unit unit = Units.closestOverlap(player.team(), worldX, worldY, 5f, u -> u.displayable());
        if(unit == null && ForkQoL.enemyHoverInfo){
            unit = Units.closestOverlap(null, worldX, worldY, 5f, u -> u.displayable() && !u.inFogTo(player.team()));
        }
        if(unit != null) return unit;

        Tile hoverTile = world.tileWorld(worldX, worldY);
        if(hoverTile != null && hoverTile.inMapArea()){
            if(hoverTile.build != null && hoverTile.build.displayable() && !hoverTile.build.inFogTo(player.team()) && hoverTile.build.inMapArea()){
                return hoverTile.build;
            }
        }
        return null;
    }

    public static boolean isTargetInteractiveInWatchlist(@Nullable Displayable target){
        return target != null && ForkQoL.isLeftSidebarActive() && ui != null && ui.sidebarfrag != null && ui.sidebarfrag.isWatchlistTargetActive(target);
    }

    public static boolean isTargetHeaderInteractive(@Nullable PlacementFragment frag, @Nullable Displayable target){
        return (frag != null && target != null && frag.lockedTarget() == target && !frag.isLockedLost())
            || isTargetInteractiveInWatchlist(target);
    }

    public static Table addTargetHeaderRow(Table parent, Displayable target, Cons<Table> contentBuilder){
        return addStickerActionRow(
            parent,
            () -> isTargetHeaderInteractive(ui != null && ui.hudfrag != null ? ui.hudfrag.blockfrag : null, target),
            () -> {
                PlacementFragment frag = ui != null && ui.hudfrag != null ? ui.hudfrag.blockfrag : null;
                if(frag != null && frag.lockedTarget() == target){
                    frag.focusLockedTarget();
                }else if(frag != null){
                    frag.focusTarget(target);
                }
            },
            contentBuilder
        );
    }

    public static Table addStickerActionRow(Table parent, Boolp interactive, Runnable onClick, Cons<Table> contentBuilder){
        boolean[] hovered = {false};
        boolean[] directPressed = {false};
        Table row = new Table(){
            @Override
            public void draw(){
                if(interactive.get()){
                    PlacementFragment frag = ui != null && ui.hudfrag != null ? ui.hudfrag.blockfrag : null;
                    boolean sidebarPressed = ui != null && ui.sidebarfrag != null && ui.sidebarfrag.isStickerPressedNotDragging();
                    boolean pressed = hovered[0] && ((frag != null && frag.stickerPressed && !frag.draggingSticker) || sidebarPressed);
                    float bgAlpha = pressed ? 0.24f : hovered[0] ? 0.16f : 0.06f;
                    Draw.color(1f, 1f, 1f, bgAlpha * parentAlpha);
                    Fill.crect(x, y, width, height);
                    Draw.reset();
                }
                super.draw();
            }
        };
        row.touchable = Touchable.enabled;
        row.margin(3f, 4f, 3f, 4f);

        Table content = new Table();
        content.touchable = Touchable.disabled;
        contentBuilder.get(content);
        row.add(content).growX().left();

        Image arrow = row.image(Icon.rightOpen).size(16f).center().right().padLeft(4f).get();
        arrow.touchable = Touchable.disabled;
        arrow.visible = interactive.get();

        row.update(() -> {
            boolean canClick = interactive.get();
            arrow.visible = canClick;
            arrow.color.set(hovered[0] && canClick ? Color.white : Color.lightGray);
            if(hovered[0] && !canClick){
                hovered[0] = false;
                if(Core.graphics != null) Core.graphics.restoreCursor();
            }
        });

        row.addListener(new InputListener(){
            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                if(pointer == -1 && interactive.get()){
                    hovered[0] = true;
                    if(Core.graphics != null) Core.graphics.cursor(SystemCursor.hand);
                }
            }

            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                if(pointer == -1 && hovered[0]){
                    hovered[0] = false;
                    if(Core.graphics != null) Core.graphics.restoreCursor();
                }
            }

            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button == KeyCode.mouseLeft && pointer == 0 && interactive.get()){
                    PlacementFragment frag = ui != null && ui.hudfrag != null ? ui.hudfrag.blockfrag : null;
                    if(frag != null && frag.topTable != null && row.isDescendantOf(frag.topTable)){
                        frag.setPendingStickerClick(onClick);
                    }else if(ui != null && ui.sidebarfrag != null && ui.sidebarfrag.isInStickersList(row)){
                        ui.sidebarfrag.setPendingStickerClick(onClick);
                    }else{
                        directPressed[0] = true;
                        return true;
                    }
                }
                return false;
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(directPressed[0] && button == KeyCode.mouseLeft && pointer == 0){
                    directPressed[0] = false;
                    if(interactive.get() && x >= 0f && y >= 0f && x <= row.getWidth() && y <= row.getHeight()){
                        onClick.run();
                    }
                }
            }
        });

        parent.add(row).growX().left();
        return row;
    }

    public static Table addProcessorControlRow(Table parent, Prov<Building> controllerProv){
        int[] lastPos = {Integer.MIN_VALUE, Integer.MIN_VALUE};
        boolean[] lastShowPos = {false};
        Table[] infoHolder = {null};
        Runnable rebuildInfo = () -> {
            Table info = infoHolder[0];
            if(info == null) return;
            info.clearChildren();
            info.add(Blocks.microProcessor.emoji() + " " + Core.bundle.get("units.processorcontrol")).growX().wrap().left();
            Building ctrl = controllerProv.get();
            boolean showPos = ctrl != null && (Core.settings.getBool("mouseposition") || Core.settings.getBool("position"));
            lastShowPos[0] = showPos;
            lastPos[0] = ctrl != null ? ctrl.tileX() : Integer.MIN_VALUE;
            lastPos[1] = ctrl != null ? ctrl.tileY() : Integer.MIN_VALUE;
            if(showPos){
                info.row();
                info.add("[lightgray](" + ctrl.tileX() + ", " + ctrl.tileY() + ")").growX().wrap().left();
            }
        };

        Table row = addStickerActionRow(
            parent,
            () -> {
                PlacementFragment frag = ui != null && ui.hudfrag != null ? ui.hudfrag.blockfrag : null;
                Building ctrl = controllerProv.get();
                Team team = player != null ? player.team() : null;
                boolean activeTarget = (frag != null && frag.lockedTarget() != null && !frag.isLockedLost())
                    || (ForkQoL.isLeftSidebarActive() && ui != null && ui.sidebarfrag != null && ui.sidebarfrag.hasAnyActiveWatchlistTarget());
                return activeTarget && canFocusProcessor(ctrl, team, ForkQoL.enemyHoverInfo);
            },
            () -> {
                PlacementFragment frag = ui != null && ui.hudfrag != null ? ui.hudfrag.blockfrag : null;
                Building target = controllerProv.get();
                if(frag != null && target != null){
                    frag.focusProcessor(target);
                }
            },
            info -> {
                infoHolder[0] = info;
                rebuildInfo.run();
            }
        );

        row.update(() -> {
            Building ctrl = controllerProv.get();
            boolean showPos = ctrl != null && (Core.settings.getBool("mouseposition") || Core.settings.getBool("position"));
            int tx = ctrl != null ? ctrl.tileX() : Integer.MIN_VALUE;
            int ty = ctrl != null ? ctrl.tileY() : Integer.MIN_VALUE;
            if(showPos != lastShowPos[0] || tx != lastPos[0] || ty != lastPos[1]){
                rebuildInfo.run();
            }
        });

        return row;
    }

    /** @return the thing being hovered over. */
    public @Nullable Displayable hovered(){
        Vec2 v = topTable.stageToLocalCoordinates(Core.input.mouse());

        //if the mouse intersects the table or the UI has the mouse, no hovering can occur
        if(Core.scene.hasMouse(Core.input.mouseX(), Core.input.mouseY()) || topTable.hit(v.x, v.y, false) != null) return null;

        Displayable worldTarget = hoveredWorldTarget();
        if(worldTarget != null) return worldTarget;

        //check tile being hovered over
        Tile hoverTile = world.tileWorld(Core.input.mouseWorld().x, Core.input.mouseWorld().y);
        if(hoverTile != null && hoverTile.inMapArea() && hoverTile.displayable()){
            return hoverTile;
        }

        return null;
    }
}
