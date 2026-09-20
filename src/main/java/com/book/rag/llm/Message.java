package com.book.rag.llm;

/** 对话消息，不可变。role 取值 system | user | assistant。 */
public class Message {
    private final String role;
    private final String content;

    public Message(String role, String content) {
        this.role = role;
        this.content = content;
    }

    public String getRole() {
        return role;
    }

    public String getContent() {
        return content;
    }
}
