package com.tornado;

import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;

public class SirenBlock extends Block {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("tornado", "siren");
    private static final SoundEvent WAIL = SoundEvent.createVariableRangeEvent(ID);

    public SirenBlock(BlockBehaviour.Properties props) {
        super(props);
    }

    static void register() {
        Registry.register(BuiltInRegistries.SOUND_EVENT, ID, WAIL);
        Block block = Registry.register(BuiltInRegistries.BLOCK, ID,
                new SirenBlock(BlockBehaviour.Properties.of().strength(50f, 1200f)));
        Registry.register(BuiltInRegistries.ITEM, ID, new BlockItem(block, new Item.Properties()));
        ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.REDSTONE_BLOCKS)
                .register(entries -> entries.accept(block));
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moving) {
        if (!level.isClientSide) level.scheduleTick(pos, this, 10);
    }

    @Override
    protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        boolean danger = TornadoMod.tornadoNear(level, pos);
        if (danger) level.playSound(null, pos, WAIL, SoundSource.RECORDS, 12f, 1f);
        level.scheduleTick(pos, this, danger ? 160 : 20);
    }
}
