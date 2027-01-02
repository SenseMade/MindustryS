package mindustry.ui.fragments;

import arc.*;
import arc.Input.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.scene.*;
import arc.scene.ui.*;
import arc.scene.ui.Label.*;
import arc.scene.ui.TextField.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.input.*;
import mindustry.ui.*;

import static arc.Core.*;
import static mindustry.Vars.*;

public class ChatFragment extends Table{
    private static final int messagesShown = 10;
    private Seq<String> messages = new Seq<>();
    private float fadetime;
    private boolean shown = false;
    private TextField chatfield;
    private Label fieldlabel = new Label(">");
    private ChatMode mode = ChatMode.normal;
    private Font font;
    private GlyphLayout layout = new GlyphLayout();
    private float offsetx = Scl.scl(4), offsety = Scl.scl(4), fontoffsetx = Scl.scl(2), chatspace = Scl.scl(50);
    private Color shadowColor = new Color(0, 0, 0, 0.5f);
    private float textspacing = Scl.scl(10);
    private Seq<String> history = new Seq<>();
    private int historyPos = 0;
    private int scrollPos = 0;
    private boolean lastFrameHadFocus;

    public ChatFragment(){
        super();

        setFillParent(true);
        font = Fonts.def;

        visible(() -> {
            if(!ForkQoL.isLeftSidebarActive() && !net.active() && messages.size > 0){
                clearMessages();

                if(shown){
                    hide();
                }
            }

            return !ForkQoL.isLeftSidebarActive() && net.active() && ui.hudfrag.shown();
        });

        update(() -> {
            if(ForkQoL.isLeftSidebarActive()) return;
            boolean hasOtherFocus = (scene.getKeyboardFocus() != null && !chatfield.hasKeyboard()) && !(ui.minimapfrag.shown() && !(scene.getKeyboardFocus() instanceof TextField));

            if(net.active() && input.keyTap(Binding.chat) && !ImeInputGuard.isEnterBlockedByIme(chatfield) && !hasOtherFocus && !lastFrameHadFocus && !ui.consolefrag.shown()){
                toggle();
            }

            if(shown){
                if(input.keyTap(Binding.chatHistoryPrev) && historyPos < history.size - 1){
                    if(historyPos == 0) history.set(0, chatfield.getText());
                    historyPos++;
                    updateChat();
                }
                if(input.keyTap(Binding.chatHistoryNext) && historyPos > 0){
                    historyPos--;
                    updateChat();
                }
                if(input.keyTap(Binding.chatMode)){
                    nextMode();
                }
                scrollPos = (int)Mathf.clamp(scrollPos + input.axis(Binding.chatScroll), 0, Math.max(0, messages.size - messagesShown));
            }

            lastFrameHadFocus = hasOtherFocus;
        });

        history.insert(0, "");
        setup();
    }

    public void build(Group parent){
        scene.add(this);
    }

    public void clearMessages(){
        messages.clear();
        history.clear();
        history.insert(0, "");
        if(ui != null && ui.sidebarfrag != null){
            ui.sidebarfrag.onChatCleared();
        }
    }

    private void setup(){
        fieldlabel.setStyle(new LabelStyle(fieldlabel.getStyle()));
        fieldlabel.getStyle().font = font;
        fieldlabel.setStyle(fieldlabel.getStyle());

        chatfield = new TextField("", new TextFieldStyle(scene.getStyle(TextFieldStyle.class)));
        chatfield.setMaxLength(Vars.maxTextLength);
        chatfield.getStyle().background = null;
        chatfield.getStyle().fontColor = Color.white;
        chatfield.setStyle(chatfield.getStyle());

        chatfield.typed(this::handleType);

        bottom().left().marginBottom(offsety).marginLeft(offsetx * 2).add(fieldlabel).padBottom(6f);

        add(chatfield).padBottom(offsety).padLeft(offsetx).growX().padRight(offsetx).height(28);

        if(Vars.mobile){
            marginBottom(105f);
            marginRight(240f);
        }
    }

    //no mobile support.
    private void handleType(char c){
        expandEmojiInField(chatfield, c);
    }

    public void expandEmojiInField(TextField field, char c){
        if(field == null) return;
        int cursor = field.getCursorPosition();
        if(c == ':'){
            int index = field.getText().lastIndexOf(':', cursor - 2);
            if(index >= 0 && index < cursor){
                String text = field.getText().substring(index + 1, cursor - 1);
                String uni = Fonts.getUnicodeStr(text);
                if((uni == null || uni.isEmpty()) && Iconc.codes.containsKey(text)) uni = Character.toString((char)Iconc.codes.get(text));
                if(uni != null && !uni.isEmpty()){
                    field.setText(field.getText().substring(0, index) + uni + field.getText().substring(cursor));
                    field.setCursorPosition(index + uni.length());
                }
            }
        }
    }

    protected void rect(float x, float y, float w, float h){
        //prevents texture bindings; the string lookup is irrelevant as it is only called <10 times per frame, and maps are very fast anyway
        Draw.rect("whiteui", x + w/2f, y + h/2f, w, h);
    }

    @Override
    public void draw(){
        if(ForkQoL.isLeftSidebarActive()) return;
        float opacity = Core.settings.getInt("chatopacity") / 100f;
        float textWidth = Math.min(Core.graphics.getWidth()/1.5f, Scl.scl(700f));

        Draw.color(shadowColor);

        if(shown){
            rect(offsetx, chatfield.y + scene.marginBottom, chatfield.getWidth() + 15f, chatfield.getHeight() - 1);
        }

        super.draw();

        float spacing = chatspace;

        chatfield.visible = shown;
        fieldlabel.visible = shown;

        Draw.color(shadowColor);
        Draw.alpha(shadowColor.a * opacity);

        float theight = offsety + spacing + getMarginBottom() + scene.marginBottom;
        for(int i = scrollPos; i < messages.size && i < messagesShown + scrollPos && (i < fadetime || shown); i++){
            String message = messages.get(i);

            layout.setText(font, message, Color.white, textWidth, Align.bottomLeft, true);
            theight += layout.height + textspacing;
            if(i - scrollPos == 0) theight -= textspacing + 1;

            font.getCache().clear();
            font.getCache().setColor(Color.white);
            font.getCache().addText(message, fontoffsetx + offsetx, offsety + theight, textWidth, Align.bottomLeft, true);

            if(!shown && fadetime - i < 1f && fadetime - i >= 0f){
                font.getCache().setAlphas((fadetime - i) * opacity);
                Draw.color(0, 0, 0, shadowColor.a * (fadetime - i) * opacity);
            }else{
                font.getCache().setAlphas(opacity);
            }

            rect(offsetx, theight - layout.height - 2, textWidth + Scl.scl(4f), layout.height + textspacing);
            Draw.color(shadowColor);
            Draw.alpha(opacity * shadowColor.a);

            font.getCache().draw();
        }

        Draw.color();

        if(fadetime > 0 && !shown){
            fadetime -= Time.delta / 180f;
        }
    }

    //ping format: "x,y [text]"
    private void checkPing(String message){
        int comma = message.indexOf(',');
        if(comma != -1){
            int space = message.indexOf(' ', comma + 1);
            //handle a space after the comma
            boolean extra = false;
            if(space == comma + 1){
                extra = true;
                space = message.indexOf(' ', comma + 2);
            }
            if(space != -1){
                int x = Strings.parseInt(message, 10, -1, 0, comma), y = Strings.parseInt(message, 10, -1, comma + 1 + (extra ? 1 : 0), space);
                if(world.tiles.in(x, y)){
                    Call.pingLocation(player, x * tilesize, y * tilesize, message.substring(space).trim());
                }
            }
        }
    }

    private void sendMessage(){
        String message = chatfield.getText().trim();
        clearChatInput();

        //avoid sending prefix-empty messages
        if(message.isEmpty() || (message.startsWith(mode.prefix) && message.substring(mode.prefix.length()).isEmpty())) return;

        if(history.size < 2 || !history.get(1).equals(message)) history.insert(1, message);

        if(tryHandleOutgoingTranslate(message, false)) return;

        dispatchChatMessage(message, false);
    }

    private boolean tryHandleOutgoingTranslate(String rawMessage, boolean external){
        ChatTranslator.OutgoingTranslateCommand cmd = ChatTranslator.resolveOutgoingTranslate(rawMessage, mode.prefix, ForkQoL.chatSendTranslateLang);
        if(cmd == null) return false;
        if(!cmd.valid){
            if(cmd.rawLang == null || cmd.rawLang.isEmpty() || cmd.body.isEmpty()){
                addMessage("[lightgray]Usage: /tr <lang> <message> (e.g. /tr zh need cryo, /tr en ..., /tr ru ...)[]");
            }else{
                addMessage("[scarlet]Unknown language code: " + cmd.rawLang + "[]");
            }
            return true;
        }
        String target = cmd.targetLang;
        String prefix = cmd.chatPrefix;
        ChatTranslator.translateOutgoingAsync(cmd.body, target, res -> {
            if(res.error != null){
                addMessage("[scarlet][Translate] " + res.error + "[]");
                return;
            }
            String combined = prefix + res.plainText;
            if(combined.length() > maxTextLength){
                combined = combined.substring(0, maxTextLength);
            }
            dispatchChatMessage(combined, external);
        });
        return true;
    }

    private void dispatchChatMessage(String message, boolean external){
        message = UI.formatIcons(message);
        ChatTranslator.recordOwnSentMessage(message);

        checkPing(message);

        Events.fire(new ClientChatEvent(message));

        if(external && (net == null || !net.active())){
            String formatted = (netServer != null && netServer.chatFormatter != null && player != null)
                ? netServer.chatFormatter.format(player, message)
                : "[white]" + message;
            addMessage(formatted);
            if(Sounds.uiChat != null) Sounds.uiChat.play();
            if(player != null){
                player.lastText(message);
                player.textFadeTime(1f);
            }
        }else{
            Call.sendChatMessage(message);
        }
    }

    public void toggle(){
        if(ForkQoL.isLeftSidebarActive() && ui != null && ui.sidebarfrag != null){
            ui.sidebarfrag.toggleChatInput();
            return;
        }

        if(!shown){
            scene.setKeyboardFocus(chatfield);
            shown = true;
            if(mobile){
                TextInput input = new TextInput();
                input.maxLength = maxTextLength;
                input.accepted = text -> {
                    chatfield.setText(text);
                    sendMessage();
                    hide();
                    Core.input.setOnscreenKeyboardVisible(false);
                };
                input.canceled = this::hide;
                Core.input.getTextInput(input);
            }else{
                chatfield.fireClick();
            }
        }else{
            //sending chat has a delay; workaround for issue #1943
            Time.runTask(2f, () ->{
                scene.setKeyboardFocus(null);
                shown = false;
                scrollPos = 0;
                sendMessage();
            });
        }
    }

    public void hide(){
        if(ForkQoL.isLeftSidebarActive() && ui != null && ui.sidebarfrag != null){
            ui.sidebarfrag.closeChatInput();
            return;
        }
        ImeInputGuard.clearImeState(chatfield, false);
        scene.setKeyboardFocus(null);
        shown = false;
        clearChatInput();
    }

    public void updateChat(){
        chatfield.setText(mode.normalizedPrefix() + history.get(historyPos));
        updateCursor();
    }

    public void nextMode(){
        ChatMode prev = mode;

        do{
            mode = mode.next();
        }while(!mode.isValid());

        if(chatfield.getText().startsWith(prev.normalizedPrefix())){
            chatfield.setText(mode.normalizedPrefix() + chatfield.getText().substring(prev.normalizedPrefix().length()));
        }else{
            chatfield.setText(mode.normalizedPrefix());
        }

        updateCursor();
    }

    public void clearChatInput(){
        historyPos = 0;
        history.set(0, "");
        ImeInputGuard.clearImeState(chatfield, false);
        chatfield.setText(mode.normalizedPrefix());
        updateCursor();
    }

    public void updateCursor(){
        chatfield.setCursorPosition(chatfield.getText().length());
    }

    public boolean shown(){
        if(ForkQoL.isLeftSidebarActive() && ui != null && ui.sidebarfrag != null){
            return ui.sidebarfrag.isChatFocused();
        }
        return shown;
    }

    public Seq<String> getMessages(){
        return messages;
    }

    public float getFadeTime(){
        return fadetime;
    }

    public void decayFadeTime(float delta){
        if(fadetime > 0f){
            fadetime = Math.max(0f, fadetime - delta / 180f);
        }
    }

    public String getModePrefix(){
        return mode.normalizedPrefix();
    }

    public String getModeName(){
        return mode.name();
    }

    public String cycleChatMode(String currentText){
        ChatMode prev = mode;

        do{
            mode = mode.next();
        }while(!mode.isValid());

        if(currentText != null && currentText.startsWith(prev.normalizedPrefix())){
            return mode.normalizedPrefix() + currentText.substring(prev.normalizedPrefix().length());
        }
        return mode.normalizedPrefix();
    }

    public String historyPrev(String currentText){
        if(historyPos < history.size - 1){
            if(historyPos == 0) history.set(0, currentText == null ? "" : currentText);
            historyPos++;
        }
        return mode.normalizedPrefix() + history.get(historyPos);
    }

    public String historyNext(){
        if(historyPos > 0){
            historyPos--;
        }
        return mode.normalizedPrefix() + history.get(historyPos);
    }

    public void resetHistoryNav(){
        historyPos = 0;
        history.set(0, "");
    }

    public void submitExternalMessage(String rawText){
        if(net != null && net.active()){
            chatfield.setText(rawText == null ? "" : rawText);
            sendMessage();
            return;
        }
        String message = (rawText == null ? "" : rawText).trim();
        clearChatInput();
        if(message.isEmpty() || (message.startsWith(mode.prefix) && message.substring(mode.prefix.length()).isEmpty())) return;
        if(history.size < 2 || !history.get(1).equals(message)) history.insert(1, message);
        if(tryHandleOutgoingTranslate(message, true)) return;
        dispatchChatMessage(message, true);
    }

    public void addMessage(String message){
        if(message == null) return;
        messages.insert(0, message);

        fadetime += 1f;
        fadetime = Math.min(fadetime, messagesShown) + 1f;

        if(scrollPos > 0) scrollPos++;
        if(ui != null && ui.sidebarfrag != null){
            ui.sidebarfrag.onChatMessageAdded(message);
        }
    }

    private enum ChatMode{
        normal(""),
        team("/t"),
        admin("/a", player::admin)
        ;

        public String prefix;
        public Boolp valid;
        public static final ChatMode[] all = values();

        ChatMode(String prefix){
            this.prefix = prefix;
            this.valid = () -> true;
        }

        ChatMode(String prefix, Boolp valid){
            this.prefix = prefix;
            this.valid = valid;
        }

        public ChatMode next(){
            return all[(ordinal() + 1) % all.length];
        }

        public String normalizedPrefix(){
            return prefix.isEmpty() ? "" : prefix + " ";
        }

        public boolean isValid(){
            return valid.get();
        }
    }
}
