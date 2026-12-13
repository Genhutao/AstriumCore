// ============================================================================
//  org.bukkit.util.Transformation —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（2 个构造器 + 4 个 getter + equals/hashCode/toString）；
//  实现逐方法对照 paper-api 字节码（防御性拷贝构造、getter 返回内部引用、JOML 值类型）。
// ============================================================================
package org.bukkit.util;

import java.util.Objects;

import org.joml.AxisAngle4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 显示实体/变换的复合变换——<b>真实实现</b>（生成壳 8 个方法全部 UOE）。
 *
 * <p>纯 JOML 值对象：translation/scale 为 {@link Vector3f}，左右旋转为
 * {@link Quaternionf}；构造时按 paper-api 语义做防御性拷贝，getter 直接返回内部引用。
 */
public class Transformation {

    private final Vector3f translation;
    private final Quaternionf leftRotation;
    private final Vector3f scale;
    private final Quaternionf rightRotation;

    public Transformation(final Vector3f translation, final AxisAngle4f leftRotation,
                          final Vector3f scale, final AxisAngle4f rightRotation) {
        com.google.common.base.Preconditions.checkArgument(translation != null,
                "translation cannot be null");
        com.google.common.base.Preconditions.checkArgument(leftRotation != null,
                "leftRotation cannot be null");
        com.google.common.base.Preconditions.checkArgument(scale != null,
                "scale cannot be null");
        com.google.common.base.Preconditions.checkArgument(rightRotation != null,
                "rightRotation cannot be null");
        this.translation = new Vector3f(translation);
        this.leftRotation = new Quaternionf(leftRotation);
        this.scale = new Vector3f(scale);
        this.rightRotation = new Quaternionf(rightRotation);
    }

    public Transformation(final Vector3f translation, final Quaternionf leftRotation,
                          final Vector3f scale, final Quaternionf rightRotation) {
        com.google.common.base.Preconditions.checkArgument(translation != null,
                "translation cannot be null");
        com.google.common.base.Preconditions.checkArgument(leftRotation != null,
                "leftRotation cannot be null");
        com.google.common.base.Preconditions.checkArgument(scale != null,
                "scale cannot be null");
        com.google.common.base.Preconditions.checkArgument(rightRotation != null,
                "rightRotation cannot be null");
        this.translation = new Vector3f(translation);
        this.leftRotation = new Quaternionf(leftRotation);
        this.scale = new Vector3f(scale);
        this.rightRotation = new Quaternionf(rightRotation);
    }

    public Vector3f getTranslation() {
        return translation;
    }

    public Quaternionf getLeftRotation() {
        return leftRotation;
    }

    public Vector3f getScale() {
        return scale;
    }

    public Quaternionf getRightRotation() {
        return rightRotation;
    }

    @Override
    public int hashCode() {
        int hash = 7;
        hash = 11 * hash + Objects.hashCode(translation);
        hash = 11 * hash + Objects.hashCode(leftRotation);
        hash = 11 * hash + Objects.hashCode(scale);
        hash = 11 * hash + Objects.hashCode(rightRotation);
        return hash;
    }

    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null || getClass() != obj.getClass()) {
            return false;
        }
        final Transformation other = (Transformation) obj;
        return Objects.equals(translation, other.translation)
                && Objects.equals(leftRotation, other.leftRotation)
                && Objects.equals(scale, other.scale)
                && Objects.equals(rightRotation, other.rightRotation);
    }

    @Override
    public String toString() {
        return "Transformation{translation=" + translation
                + ", leftRotation=" + leftRotation
                + ", scale=" + scale
                + ", rightRotation=" + rightRotation + '}';
    }
}
