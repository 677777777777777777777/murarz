package pl.murarz;

import com.google.gson.Gson;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

public class Murarz implements ClientModInitializer {
    public static class Config {
        public String schematic = "";
        public String chestCommand = "/hus";
        public String returnCommand = "";
        public String chestPos = "";
        public int delay = 5;
        public int camSpeed = 8;
        public int teleportWait = 120;
        public boolean hasOrigin;
        public int ox, oy, oz;
        public Set<String> disabled = new HashSet<>();
    }

    public static Config cfg = new Config();
    public static final Bot bot = new Bot();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("murarz.json");

    public static void save() {
        try { Files.writeString(FILE, new Gson().toJson(cfg)); }
        catch (Exception e) { e.printStackTrace(); }
    }

    @Override
    public void onInitializeClient() {
        try {
            if (Files.exists(FILE)) cfg = new Gson().fromJson(Files.readString(FILE), Config.class);
        } catch (Exception e) { e.printStackTrace(); }

        KeyBinding gui = KeyBindingHelper.registerKeyBinding(
                new KeyBinding("Otwórz GUI", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, "Murarz"));
        KeyBinding stop = KeyBindingHelper.registerKeyBinding(
                new KeyBinding("STOP", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, "Murarz"));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (gui.wasPressed()) mc.setScreen(new MainScreen());
            while (stop.wasPressed()) bot.stop("Zatrzymano");
            bot.tick(mc);
        });

        HudRenderCallback.EVENT.register((ctx, counter) -> {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (!bot.running() || mc.options.hudHidden) return;
            Glass.panel(ctx, 8, 8, 170, 40);
            ctx.drawTextWithShadow(mc.textRenderer, "Murarz • warstwa " + bot.layer + "/" + bot.layers, 16, 15, 0xFFFFFFFF);
            ctx.drawTextWithShadow(mc.textRenderer, bot.placed + " / " + bot.total + " bloków", 16, 27, 0xFFD0E4FF);
            int w = bot.total == 0 ? 0 : 154 * bot.placed / bot.total;
            ctx.fill(16, 40, 170, 42, 0x55FFFFFF);
            ctx.fill(16, 40, 16 + w, 42, 0xFF7CC4FF);
        });
    }
}
