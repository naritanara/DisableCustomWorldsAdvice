package com.rdvdev2.disablecustomworldsadvice.test;

import com.mojang.serialization.Lifecycle;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.registries.Registries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Checks both places where vanilla warns about experimental world settings:
 * creating a world with an experimental lifecycle, and loading a world whose data pack adds a dimension.
 */
public class DisableCustomWorldsAdviceClientTest implements FabricClientGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("dcwa-gametest");

    @Override
    public void runTest(ClientGameTestContext context) {
        checkCreationWarningSkipped(context);
        checkLoadWarningSkipped(context);
    }

    private static void checkCreationWarningSkipped(ClientGameTestContext context) {
        for (Lifecycle lifecycle : new Lifecycle[]{Lifecycle.experimental(), Lifecycle.deprecated(1)}) {
            AtomicBoolean ran = new AtomicBoolean();
            boolean confirmShown = context.computeOnClient(client -> {
                WorldOpenFlows.confirmWorldCreation(client, null, lifecycle, () -> ran.set(true), false);
                return client.gui.screen() instanceof ConfirmScreen;
            });
            check(ran.get(), "world creation goes ahead at once for lifecycle " + lifecycle);
            check(!confirmShown, "no experimental or deprecated settings warning on creation for lifecycle " + lifecycle);
        }
    }

    private static void checkLoadWarningSkipped(ClientGameTestContext context) {
        TestWorldSave save;
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            world.getConnection().waitForChunksRender();
            save = world.getWorldSave();
        }

        // A data pack that adds a dimension makes the world generation settings experimental,
        // which makes vanilla show the backup and experimental settings screen on load.
        writeCustomDimensionPack(save.getSaveDirectory());

        // Open the world the way the world list does. TestWorldSave.open() is not used here because
        // it clicks through the backup screen by itself, which would hide the warning this mod removes.
        String levelId = save.getSaveDirectory().getFileName().toString();
        context.runOnClient(client -> client.createWorldOpenFlows().openWorld(levelId, () -> {
            throw new AssertionError("World opening should not be canceled");
        }));
        context.waitFor(client -> client.gui.screen() instanceof BackupConfirmScreen || client.level != null, 1200);
        boolean backupScreenShown = context.computeOnClient(client -> client.gui.screen() instanceof BackupConfirmScreen);
        if (backupScreenShown) {
            context.takeScreenshot("dcwa-unexpected-backup-screen");
        }
        check(!backupScreenShown, "no backup or experimental settings screen when loading the world");

        context.waitFor(client -> client.player != null && client.gui.screen() == null, 1200);
        String lifecycle = context.computeOnClient(client -> String.valueOf(client.getSingleplayerServer().getWorldData().worldGenSettingsLifecycle()));
        check(lifecycle.equals(Lifecycle.experimental().toString()), "the reopened world has experimental world generation settings (" + lifecycle + ")");
        ResourceKey<?> key = ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("dcwa_test", "test"));
        boolean dimensionLoaded = context.computeOnClient(client -> client.getSingleplayerServer().levelKeys().contains(key));
        check(dimensionLoaded, "the data pack dimension dcwa_test:test is loaded");
        context.takeScreenshot("dcwa-world-loaded");

        // Leave the world the same way TestSingleplayerContext.close() does, and wait for the server thread to end.
        MinecraftServer server = context.computeOnClient(Minecraft::getSingleplayerServer);
        context.runOnClient(client -> {
            client.level.disconnect(Component.translatable("menu.savingLevel"));
            client.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")), false);
        });
        context.waitFor(client -> !server.getRunningThread().isAlive(), 1200);
        context.waitTicks(1);
        context.setScreen(TitleScreen::new);
    }

    private static void writeCustomDimensionPack(Path saveDirectory) {
        Path pack = saveDirectory.resolve("datapacks").resolve("dcwa_test");
        try {
            Files.createDirectories(pack.resolve("data/dcwa_test/dimension"));
            Files.writeString(pack.resolve("pack.mcmeta"),
                    "{\"pack\":{\"description\":\"DCWA gametest dimension\",\"min_format\":129,\"max_format\":129}}");
            Files.writeString(pack.resolve("data/dcwa_test/dimension/test.json"),
                    "{\"type\":\"minecraft:overworld\",\"generator\":{\"type\":\"minecraft:debug\"}}");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        LOGGER.info("Wrote custom dimension data pack to {}", pack);
    }

    private static void check(boolean condition, String what) {
        if (!condition) {
            throw new AssertionError("Check failed: " + what);
        }
        LOGGER.info("ok: {}", what);
    }
}
