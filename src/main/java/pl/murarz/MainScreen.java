package pl.murarz;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;

public class MainScreen extends Screen {
    private final List<TextFieldWidget> fields = new ArrayList<>();
    private static final String[] LABELS = {"Komenda do skrzynki", "Komenda powrotu", "Skrzynka x y z",
            "Opóźnienie (ticki)", "Szybkość kamery (1-30)"};
    private int left, top;
    private String info = "";

    public MainScreen() { super(Text.literal("Murarz")); }

    @Override
    protected void init() {
        Murarz.Config c = Murarz.cfg;
        left = width / 2 - 150;
        top = Math.max(4, height / 2 - 115);
        fields.clear();
        String[] values = {c.chestCommand, c.returnCommand, c.chestPos, "" + c.delay, "" + c.camSpeed};
        for (int i = 0; i < values.length; i++) {
            TextFieldWidget f = new TextFieldWidget(textRenderer, left + 146, top + 58 + i * 22, 136, 12, Text.empty());
            f.setDrawsBackground(false);
            f.setMaxLength(100);
            f.setText(values[i]);
            fields.add(addDrawableChild(f));
        }
        addDrawableChild(new Glass.Button(left + 12, top + 28, 276, 18,
                () -> c.schematic.isEmpty() ? "Wybierz schematic (kliknij)" : c.schematic, this::next));
        addDrawableChild(new Glass.Button(left + 12, top + 174, 134, 18, () -> "Początek = tu", () -> {
            BlockPos b = client.player.getBlockPos().add(1, 0, 1);
            c.ox = b.getX();
            c.oy = b.getY();
            c.oz = b.getZ();
            c.hasOrigin = true;
            info = "Początek: " + b.toShortString() + " (buduje w +X i +Z)";
        }));
        addDrawableChild(new Glass.Button(left + 154, top + 174, 134, 18, () -> "Podgląd 3D", () -> {
            apply();
            try { client.setScreen(new PreviewScreen(this, Schematic.load(c.schematic))); }
            catch (Exception e) { info = "Nie da się wczytać: " + e.getMessage(); }
        }));
        addDrawableChild(new Glass.Button(left + 12, top + 198, 276, 20,
                () -> Murarz.bot.running() ? "STOP" : "START", () -> {
            apply();
            if (Murarz.bot.running()) Murarz.bot.stop("Zatrzymano");
            else { close(); Murarz.bot.start(); }
        }));
    }

    private void next() {
        List<String> files = Schematic.files();
        if (files.isEmpty()) { info = "Wrzuć .litematic/.schem do .minecraft/schematics"; return; }
        Murarz.cfg.schematic = files.get((files.indexOf(Murarz.cfg.schematic) + 1) % files.size());
    }

    private void apply() {
        Murarz.Config c = Murarz.cfg;
        c.chestCommand = fields.get(0).getText();
        c.returnCommand = fields.get(1).getText();
        c.chestPos = fields.get(2).getText();
        c.delay = number(fields.get(3).getText(), c.delay, 2, 100);
        c.camSpeed = number(fields.get(4).getText(), c.camSpeed, 1, 30);
        Murarz.save();
    }

    private static int number(String s, int fallback, int min, int max) {
        try { return Math.max(min, Math.min(max, Integer.parseInt(s.trim()))); }
        catch (NumberFormatException e) { return fallback; }
    }

    @Override
    public void renderBackground(DrawContext ctx, int mx, int my, float delta) {
        super.renderBackground(ctx, mx, my, delta);
        Glass.panel(ctx, left, top, 300, 230);
        for (int i = 0; i < LABELS.length; i++)
            Glass.round(ctx, left + 140, top + 54 + i * 22, 148, 17, 7, 0x55101825);
    }

    @Override
    public void render(DrawContext ctx, int mx, int my, float delta) {
        super.render(ctx, mx, my, delta);
        ctx.drawCenteredTextWithShadow(textRenderer, "MURARZ", width / 2, top + 11, 0xFFFFFFFF);
        for (int i = 0; i < LABELS.length; i++)
            ctx.drawTextWithShadow(textRenderer, LABELS[i], left + 14, top + 58 + i * 22, 0xFFE0EEFF);
        ctx.drawCenteredTextWithShadow(textRenderer, info, width / 2, top + 220, 0xFF9FD4FF);
    }

    @Override public void removed() { apply(); }
    @Override public boolean shouldPause() { return false; }
}
