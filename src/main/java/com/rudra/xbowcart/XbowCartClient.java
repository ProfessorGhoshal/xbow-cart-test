package com.rudra.xbowcart;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public class XbowCartClient implements ClientModInitializer {

    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(
            Identifier.fromNamespaceAndPath("xbowcart", "category")
    );

    private static KeyMapping triggerKey;
    private static KeyMapping toggleReloadKey;

    private enum Step {
        IDLE,
        PLACE_RAIL,
        PLACE_CART,
        IGNITE_FRONT,
        FIRE_CROSSBOW,
        RELOAD_CARTS
    }

    private Step currentStep = Step.IDLE;
    private boolean autoReloadEnabled = true;

    private BlockPos firePos;
    private BlockPos railPos;
    private int railSlot = -1;
    private int cartSlot = -1;
    private int flintSlot = -1;
    private int crossbowSlot = -1;

    @Override
    public void onInitializeClient() {
        triggerKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.xbowcart.trigger",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_LALT,
                CATEGORY
        ));

        toggleReloadKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.xbowcart.toggle_reload",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_RALT,
                CATEGORY
        ));

        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);
    }

    private void onClientTick(Minecraft mc) {
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        MultiPlayerGameMode gameMode = mc.gameMode;

        if (player == null || level == null || gameMode == null) {
            reset();
            return;
        }

        while (toggleReloadKey.consumeClick()) {
            autoReloadEnabled = !autoReloadEnabled;
            player.sendOverlayMessage(Component.literal(
                    "Auto-Reload TNT Minecarts: " + (autoReloadEnabled ? "ON" : "OFF")
            ));
        }

        while (triggerKey.consumeClick()) {
            if (currentStep == Step.IDLE && mc.gui.screen() == null) {
                startSequence(player, level);
            }
        }

        if (currentStep == Step.IDLE) {
            return;
        }

        switch (currentStep) {
            case PLACE_RAIL -> {
                Vec3 target = Vec3.atBottomCenterOf(railPos);
                lookAt(player, target);
                player.getInventory().setSelectedSlot(railSlot);
                gameMode.useItemOn(
                        player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(target, Direction.UP, railPos.below(), false)
                );
                currentStep = Step.PLACE_CART;
            }

            case PLACE_CART -> {
                if (!(level.getBlockState(railPos).getBlock() instanceof BaseRailBlock)) {
                    abort(player, "Rail failed to place.");
                    return;
                }
                Vec3 railTarget = Vec3.atBottomCenterOf(railPos).add(0.0, 0.0625, 0.0);
                lookAt(player, railTarget);
                player.getInventory().setSelectedSlot(cartSlot);
                gameMode.useItemOn(
                        player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(railTarget, Direction.UP, railPos, false)
                );
                currentStep = Step.IGNITE_FRONT;
            }

            case IGNITE_FRONT -> {
                Vec3 fireTarget = Vec3.atBottomCenterOf(firePos);
                lookAt(player, fireTarget);
                player.getInventory().setSelectedSlot(flintSlot);
                gameMode.useItemOn(
                        player,
                        InteractionHand.MAIN_HAND,
                        new BlockHitResult(fireTarget, Direction.UP, firePos.below(), false)
                );
                currentStep = Step.FIRE_CROSSBOW;
            }

            case FIRE_CROSSBOW -> {
                player.getInventory().setSelectedSlot(crossbowSlot);
                ItemStack held = player.getInventory().getItem(crossbowSlot);

                // Aim through the fire block directly into the TNT minecart hitbox
                Vec3 cartAim = Vec3.atBottomCenterOf(railPos).add(0.0, 0.30, 0.0);
                lookAt(player, cartAim);

                if (held.is(Items.CROSSBOW) && CrossbowItem.isCharged(held)) {
                    gameMode.useItem(player, InteractionHand.MAIN_HAND);
                } else {
                    player.sendOverlayMessage(Component.literal("Crossbow not charged - switched only."));
                }

                if (autoReloadEnabled) {
                    currentStep = Step.RELOAD_CARTS;
                } else {
                    reset();
                }
            }

            case RELOAD_CARTS -> {
                if (mc.gui.screen() != null || player.containerMenu != player.inventoryMenu) {
                    reset();
                    return;
                }

                Inventory inv = player.getInventory();
                int targetHotbarSlot = (cartSlot >= 0 && cartSlot < 9 && inv.getItem(cartSlot).isEmpty())
                        ? cartSlot
                        : findFirstEmptyHotbarSlot(inv);

                if (targetHotbarSlot == -1) {
                    reset();
                    return;
                }

                int backpackCartSlot = findBackpackTntMinecart(inv);
                if (backpackCartSlot == -1) {
                    player.sendOverlayMessage(Component.literal("No TNT Minecarts left in inventory!"));
                    reset();
                    return;
                }

                gameMode.handleContainerInput(
                        player.inventoryMenu.containerId,
                        backpackCartSlot,
                        targetHotbarSlot,
                        ContainerInput.SWAP,
                        player
                );
                player.sendOverlayMessage(Component.literal("Reloaded 1 TNT Minecart."));
                reset();
            }

            case IDLE -> {
            }
        }
    }

    private void startSequence(LocalPlayer player, ClientLevel level) {
        if (!findHotbarItems(player.getInventory())) {
            abort(player, "Need Rail, TNT Minecart, Flint & Steel, and Crossbow in hotbar.");
            return;
        }

        Direction facing = player.getDirection();
        BlockPos base = player.blockPosition();
        BlockPos candidateFire = base.relative(facing, 2);
        BlockPos candidateRail = base.relative(facing, 3);

        if (!isPlaceable(level, candidateFire)
                || !isPlaceable(level, candidateRail)
                || !level.getBlockState(candidateRail.above()).canBeReplaced()) {
            abort(player, "Blocked! Need clear space 2-3 blocks ahead.");
            return;
        }

        this.firePos = candidateFire;
        this.railPos = candidateRail;
        this.currentStep = Step.PLACE_RAIL;
    }

    private boolean isPlaceable(ClientLevel level, BlockPos pos) {
        BlockPos support = pos.below();
        return level.getBlockState(pos).canBeReplaced()
                && level.getBlockState(support).isFaceSturdy(level, support, Direction.UP);
    }

    private boolean findHotbarItems(Inventory inv) {
        railSlot = -1;
        cartSlot = -1;
        flintSlot = -1;
        crossbowSlot = -1;

        for (int i = 0; i < 9; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) continue;

            if (railSlot == -1 && isAnyRail(stack)) {
                railSlot = i;
            } else if (cartSlot == -1 && stack.is(Items.TNT_MINECART)) {
                cartSlot = i;
            } else if (flintSlot == -1 && stack.is(Items.FLINT_AND_STEEL)) {
                flintSlot = i;
            } else if (crossbowSlot == -1 && stack.is(Items.CROSSBOW)) {
                crossbowSlot = i;
            }
        }
        return railSlot != -1 && cartSlot != -1 && flintSlot != -1 && crossbowSlot != -1;
    }

    private static int findFirstEmptyHotbarSlot(Inventory inv) {
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    private static int findBackpackTntMinecart(Inventory inv) {
        for (int i = 9; i < 36; i++) {
            if (inv.getItem(i).is(Items.TNT_MINECART)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isAnyRail(ItemStack stack) {
        return stack.is(Items.RAIL)
                || stack.is(Items.POWERED_RAIL)
                || stack.is(Items.DETECTOR_RAIL)
                || stack.is(Items.ACTIVATOR_RAIL);
    }

    private static void lookAt(LocalPlayer player, Vec3 target) {
        Vec3 eyePos = player.getEyePosition();
        double dx = target.x - eyePos.x;
        double dy = target.y - eyePos.y;
        double dz = target.z - eyePos.z;
        double horizDist = Math.sqrt(dx * dx + dz * dz);

        float yaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
        float pitch = (float) (-(Mth.atan2(dy, horizDist) * (180.0 / Math.PI)));

        player.setYRot(yaw);
        player.setXRot(Mth.clamp(pitch, -90.0f, 90.0f));
    }

    private void abort(LocalPlayer player, String reason) {
        player.sendOverlayMessage(Component.literal(reason));
        reset();
    }

    private void reset() {
        currentStep = Step.IDLE;
        firePos = null;
        railPos = null;
    }
}
