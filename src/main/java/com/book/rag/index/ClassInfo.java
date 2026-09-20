package com.book.rag.index;

/**
 * {@code class_info} 表的一行（中图法分类）。分类语料的来源。
 *
 * <p>本项目此前没有任何 DAO 读过 {@code class_info}，语义上它属于
 * "语料来源模型"而非图书业务领域模型，故与 {@link DocumentBuilder} 同包。
 */
public class ClassInfo {

    private int classId;
    private String className;

    public ClassInfo() {
    }

    public ClassInfo(int classId, String className) {
        this.classId = classId;
        this.className = className;
    }

    public int getClassId() {
        return classId;
    }

    public void setClassId(int classId) {
        this.classId = classId;
    }

    /** 可能为 null（表约束 NOT NULL，但代码不依赖这一点）。 */
    public String getClassName() {
        return className;
    }

    public void setClassName(String className) {
        this.className = className;
    }

    @Override
    public String toString() {
        return "ClassInfo{" + classId + ", " + className + "}";
    }
}
