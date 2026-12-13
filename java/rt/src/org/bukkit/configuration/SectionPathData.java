package org.bukkit.configuration;

import java.util.Collections;
import java.util.List;

/**
 * 一个配置路径条目（值 + 前置注释 + 行尾注释）。
 *
 * <p>与真实 Paper API 的 {@code SectionPathData} 等价（package-private，插件不引用）：
 * {@link MemorySection} 的内部 map 是 {@code Map<String, SectionPathData>}，
 * 因此注释可以按路径保存，配置文件保存时可原样写回。
 */
final class SectionPathData {

    private Object data;
    private List<String> comments;
    private List<String> inlineComments;

    SectionPathData(final Object data) {
        this.data = data;
        this.comments = Collections.emptyList();
        this.inlineComments = Collections.emptyList();
    }

    public Object getData() {
        return data;
    }

    public void setData(final Object data) {
        this.data = data;
    }

    public List<String> getComments() {
        return comments;
    }

    public void setComments(final List<String> comments) {
        this.comments = (comments == null) ? Collections.emptyList()
                : Collections.unmodifiableList(comments);
    }

    public List<String> getInlineComments() {
        return inlineComments;
    }

    public void setInlineComments(final List<String> inlineComments) {
        this.inlineComments = (inlineComments == null) ? Collections.emptyList()
                : Collections.unmodifiableList(inlineComments);
    }
}
