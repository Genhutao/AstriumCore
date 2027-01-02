package com.mcchajian.rt.inventory;

import com.mcchajian.rt.BlockRegistry;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.ShulkerBox;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import static com.mcchajian.rt.inventory.Nbt.*;

/** Paper's BlockStateMeta view of a portable box. Editing a returned state
 * leaves the original meta unchanged until setBlockState is called. */
final class ShulkerMeta extends ItemMetaImpl implements BlockStateMeta {
    final Material material;

    ShulkerMeta(Material material) {
        this.material = material;
    }

    @Override public ShulkerMeta clone() { return (ShulkerMeta) copy(); }

    @Override public boolean hasBlockState() {
        return containerContents != null || boxLock != null || boxValues != null;
    }

    @Override public void clearBlockState() {
        containerContents = null;
        boxLock = null;
        boxValues = null;
    }

    @Override public BlockState getBlockState() {
        var item = new ItemStack(material);
        item.setItemMeta(this);
        var image = (CompoundTag) fromNamedBytes(ShulkerBoxes.placement(item));
        int state = BlockRegistry.stateOfMaterial(material);
        var part = new TileImage.Part(0, 0, 0, state, 0, 0, 0, ContainerContents.SHULKER_SIZE, image);
        return ContainerState.from(TileImage.detached(part), true);
    }

    @Override public void setBlockState(BlockState state) {
        if (!(state instanceof ShulkerBox) || !(state instanceof ContainerState box)
                || !ContainerContents.isShulker(state.getType()))
            throw new IllegalArgumentException("Expected a shulker box block state");
        box.copyToItem(this);
    }
}
