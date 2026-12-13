package pl.murarz;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import net.minecraft.util.hit.BlockHitResult;

import java.util.List;
import java.util.function.Supplier;

public class MainScreen extends Screen {
    private TextFieldWidget chest;
    private int left, top;
    private String info = "";
    private static final String[] CAM = {"wolna", "normalna", "szybka"};

    public MainScreen() { super(Text.literal("Murarz")); }

    @Override
    protected void init() {
        Murarz.Config c = Murarz.cfg;
        left = width / 2 - 150;
        top = Math.max(4, height / 2 - 100);
        chest = new TextFieldWidget(textRenderer, left + 112, top + 62, 164, 12, Text.empty());
        chest.setDrawsBackground(false);
        chest.setText(c.chestPos);
        addDrawableChild(chest);
        button(12, 30, 276, () -> c.schematic.isEmpty() ? "Wybierz schematic (kliknij)" : c.schematic, this::next);
        button(12, 82, 276, () -> "Skrzynka = ta, na którą patrzę", () -> {
            if (client.crosshairTarget instanceof BlockHitResult hit
                    && client.world.getBlockEntity(hit.getBlockPos()) != null) {
                BlockPos b = hit.getBlockPos();
                chest.setText(b.getX() + " " + b.getY() + " " + b.getZ());
                info = "Zapisano skrzynkę";
            } else info = "Najpierw spójrz na skrzynkę, potem otwórz GUI";
        });
        button(12, 106, 134, () -> "Kamera: " + CAM[Math.floorMod(c.camMode, 3)],
                () -> c.camMode = Math.floorMod(c.camMode + 1, 3));
        button(154, 106, 134, () -> "Tempo: " + (c.delay >= 8 ? "wolne" : c.delay >= 5 ? "normalne" : "szybkie"),
                () -> c.delay = c.delay >= 8 ? 5 : c.delay >= 5 ? 3 : 8);
        button(12, 130, 134, () -> "Początek = tu", () -> {
            BlockPos b = client.player.getBlockPos().add(1, 0, 1);
            c.ox = b.getX();
            c.oy = b.getY();
            c.oz = b.getZ();
            c.hasOrigin = true;
            Murarz.bot.load();
            info = "Początek: " + b.toShortString() + " (buduje w +X i +Z)";
        });
        button(154, 130, 134, () -> "Hologram: " + (c.holo ? "wł" : "wył"), () -> {
            c.holo = !c.holo;
            Murarz.bot.load();
        });
        button(12, 154, 134, () -> "Podgląd 3D", () -> {
            apply();
            try { client.setScreen(new PreviewScreen(this, Schematic.load(c.schematic))); }
            catch (Exception e) { info = "Nie da się wczytać: " + e.getMessage(); }
        });
        button(154, 154, 134, () -> Murarz.bot.running() ? "STOP" : "START", () -> {
            apply();
            if (Murarz.bot.running()) Murarz.bot.stop("Zatrzymano");
            else { close(); Murarz.bot.start(); }
        });
    }

    private void button(int x, int y, int w, Supplier<String> label, Runnable action) {
        addDrawableChild(new Glass.Button(left + x, top + y, w, 19, label, action));
    }

    private void next() {
        List<String> files = Schematic.files();
        if (files.isEmpty()) { info = "Wrzuć .litematic/.schem do .minecraft/schematics"; return; }
        Murarz.cfg.schematic = files.get((files.indexOf(Murarz.cfg.schematic) + 1) % files.size());
        if (Murarz.cfg.hasOrigin) Murarz.bot.load();
    }

    private void apply() {
        Murarz.cfg.chestPos = chest.getText();
        Murarz.save();
    }

    @Override
    public void renderBackground(DrawContext ctx, int mx, int my, float delta) {
        Glass.panel(ctx, left, top, 300, 200);
        Glass.round(ctx, left + 106, top + 58, 176, 17, 8, 0x66101825);
    }

    @Override
    public void render(DrawContext ctx, int mx, int my, float delta) {
        super.render(ctx, mx, my, delta);
        ctx.drawCenteredTextWithShadow(textRenderer, "MURARZ", width / 2, top + 11, 0xFFFFFFFF);
        ctx.drawTextWithShadow(textRenderer, "Skrzynka x y z", left + 16, top + 62, 0xFFFFFFFF);
        ctx.drawCenteredTextWithShadow(textRenderer, info, width / 2, top + 182, 0xFFBFE2FF);
    }

    @Override public void removed() { apply(); }
    @Override public boolean shouldPause() { return false; }
}
