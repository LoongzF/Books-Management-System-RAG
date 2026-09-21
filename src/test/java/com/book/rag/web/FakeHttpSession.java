package com.book.rag.web;

import javax.servlet.ServletContext;
import javax.servlet.http.HttpSession;
import javax.servlet.http.HttpSessionContext;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;

/**
 * {@link HttpSession} 的内存替身：只实现 {@code GET/SET/REMOVE} 与 {@code getId}，
 * 其余方法一律 {@link UnsupportedOperationException}。
 *
 * <h3>为什么不用 spring-test 的 {@code MockHttpSession}</h3>
 * 本项目锁定的 {@code servlet-api} 是 2008 年的 {@code 3.0-alpha-1}，它<b>没有</b>
 * {@code javax.servlet.SessionCookieConfig} 这个类。而 spring-test 的
 * {@code MockServletContext}（{@code MockHttpSession} 的父类依赖）在类初始化时就持有
 * 该类型字段，于是加载即 {@code NoClassDefFoundError}。实测确认无法绕开：
 * 只要 {@code mock.web} 包被触碰就炸。<b>改 pom 换 servlet-api 违反本任务的
 * "零新增依赖、pom 不得修改"约束</b>，因此这里自己实现那个只有 6 个方法用得上的接口。
 *
 * <p>未实现的方法抛 {@code UnsupportedOperationException} 而不是返回默认值，
 * 是刻意的：一旦将来有代码开始调用 {@code getCreationTime()} 之类，
 * 测试会立刻以明确的消息失败，而不是静默拿到一个假值 0。
 */
class FakeHttpSession implements HttpSession {

    private final Map<String, Object> attributes = new HashMap<String, Object>();

    @Override
    public Object getAttribute(String name) {
        return attributes.get(name);
    }

    @Override
    public void setAttribute(String name, Object value) {
        if (value == null) {
            attributes.remove(name);
        } else {
            attributes.put(name, value);
        }
    }

    @Override
    public void removeAttribute(String name) {
        attributes.remove(name);
    }

    @Override
    public String getId() {
        return "fake-session";
    }

    @Override
    public boolean isNew() {
        return false;
    }

    /** 便于断言"到底往会话里写了什么"；返回快照，调用方改它不影响会话。 */
    Map<String, Object> attributesSnapshot() {
        return new HashMap<String, Object>(attributes);
    }

    @Override
    public Enumeration<String> getAttributeNames() {
        return Collections.enumeration(attributes.keySet());
    }

    // ---------------- 以下均不被本模块使用 ----------------

    @Override
    public long getCreationTime() {
        throw new UnsupportedOperationException("测试替身只支持属性读写");
    }

    @Override
    public long getLastAccessedTime() {
        throw new UnsupportedOperationException("测试替身只支持属性读写");
    }

    @Override
    public ServletContext getServletContext() {
        throw new UnsupportedOperationException("测试替身不提供 ServletContext");
    }

    @Override
    public void setMaxInactiveInterval(int interval) {
        throw new UnsupportedOperationException("测试替身不支持超时设置");
    }

    @Override
    public int getMaxInactiveInterval() {
        throw new UnsupportedOperationException("测试替身不支持超时设置");
    }

    @Override
    @SuppressWarnings("deprecation")
    public HttpSessionContext getSessionContext() {
        throw new UnsupportedOperationException("已废弃接口，测试替身不实现");
    }

    @Override
    @SuppressWarnings("deprecation")
    public Object getValue(String name) {
        return getAttribute(name);
    }

    @Override
    @SuppressWarnings("deprecation")
    public String[] getValueNames() {
        throw new UnsupportedOperationException("已废弃接口，测试替身不实现");
    }

    @Override
    @SuppressWarnings("deprecation")
    public void putValue(String name, Object value) {
        setAttribute(name, value);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void removeValue(String name) {
        removeAttribute(name);
    }

    @Override
    public void invalidate() {
        attributes.clear();
    }
}
