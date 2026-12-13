// ============================================================================
//  org.bukkit.util.RayTraceResult —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（私有全参构造 + 6 个公开构造器 + 4 个 getter +
//  hashCode/equals/toString）；实现逐方法对照 paper-api 字节码。
//  这是「真实结果对象」：BoundingBox.rayTrace / 射线类 API 依赖它。
// ============================================================================
package org.bukkit.util;

import java.util.Objects;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;

/**
 * 射线检测结果——<b>真实实现</b>（生成壳 8 个方法全部 UOE，且唯一构造器是 athrow 桩）。
 *
 * <p>不可变值对象：位置向量在构造/读取时 clone（与 paper-api 一致），
 * {@link #equals}/{@link #hashCode} 覆盖位置、命中方块、命中面、命中实体。
 */
public class RayTraceResult {

    private final Vector hitPosition;
    private final Block hitBlock;
    private final BlockFace hitBlockFace;
    private final Entity hitEntity;

    private RayTraceResult(final Vector hitPosition, final Block hitBlock,
                           final BlockFace hitBlockFace, final Entity hitEntity) {
        com.google.common.base.Preconditions.checkArgument(hitPosition != null,
                "Hit position is null!");
        this.hitPosition = hitPosition.clone();
        this.hitBlock = hitBlock;
        this.hitBlockFace = hitBlockFace;
        this.hitEntity = hitEntity;
    }

    public RayTraceResult(final Vector hitPosition) {
        this(hitPosition, null, null, null);
    }

    public RayTraceResult(final Vector hitPosition, final BlockFace hitBlockFace) {
        this(hitPosition, null, hitBlockFace, null);
    }

    public RayTraceResult(final Vector hitPosition, final Block hitBlock,
                          final BlockFace hitBlockFace) {
        this(hitPosition, hitBlock, hitBlockFace, null);
    }

    public RayTraceResult(final Vector hitPosition, final Entity hitEntity) {
        this(hitPosition, null, null, hitEntity);
    }

    public RayTraceResult(final Vector hitPosition, final Entity hitEntity,
                          final BlockFace hitBlockFace) {
        this(hitPosition, null, hitBlockFace, hitEntity);
    }

    public Vector getHitPosition() {
        return hitPosition.clone();
    }

    public Block getHitBlock() {
        return hitBlock;
    }

    public BlockFace getHitBlockFace() {
        return hitBlockFace;
    }

    public Entity getHitEntity() {
        return hitEntity;
    }

    @Override
    public int hashCode() {
        int hash = 1;
        hash = 31 * hash + hitPosition.hashCode();
        hash = 31 * hash + (hitBlock == null ? 0 : hitBlock.hashCode());
        hash = 31 * hash + (hitBlockFace == null ? 0 : hitBlockFace.hashCode());
        hash = 31 * hash + (hitEntity == null ? 0 : hitEntity.hashCode());
        return hash;
    }

    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof RayTraceResult)) {
            return false;
        }
        final RayTraceResult other = (RayTraceResult) obj;
        return hitPosition.equals(other.hitPosition)
                && Objects.equals(hitBlock, other.hitBlock)
                && Objects.equals(hitBlockFace, other.hitBlockFace)
                && Objects.equals(hitEntity, other.hitEntity);
    }

    @Override
    public String toString() {
        final StringBuilder builder = new StringBuilder();
        builder.append("RayTraceResult [hitPosition=");
        builder.append(hitPosition);
        builder.append(", hitBlock=");
        builder.append(hitBlock);
        builder.append(", hitBlockFace=");
        builder.append(hitBlockFace);
        builder.append(", hitEntity=");
        builder.append(hitEntity);
        builder.append(']');
        return builder.toString();
    }
}
