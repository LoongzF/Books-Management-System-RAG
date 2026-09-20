package com.book.rag.vector;

import com.book.rag.model.RagDocument;
import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * 替身本身也要可信：Task 4 的测试建立在 {@link InMemoryVectorStore} 之上，
 * 若它与 {@link JdbcVectorStore} 语义不一致，Task 4 的绿灯就是假的。
 * 这里覆盖生产实现无法在线验证的 {@code deleteAll()}（对真实库执行等于毁掉真实索引）。
 *
 * <p>每个方法都用局部变量建自己的 store，不共享实例字段 —— surefire 配了
 * {@code parallel=methods}，方法级并行跑在同一个测试实例上，共享字段会让
 * {@code count()} 断言互相污染。
 */
public class InMemoryVectorStoreTest {

    @Test
    public void 空存储的count为0且loadAll为空() {
        InMemoryVectorStore store = new InMemoryVectorStore();

        Assert.assertEquals(store.count(), 0);
        Assert.assertTrue(store.loadAll().isEmpty());
        Assert.assertNull(store.findByDocId("book:1"));
    }

    @Test
    public void upsert后按docId可查回同一对象() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        RagDocument doc = doc("book:1");

        store.upsert(doc);

        Assert.assertSame(store.findByDocId("book:1"), doc);
        Assert.assertEquals(store.count(), 1);
    }

    @Test
    public void 同一docId重复upsert是覆盖() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsert(doc("book:1"));
        RagDocument replacement = doc("book:1");
        replacement.setTitle("新标题");

        store.upsert(replacement);

        Assert.assertEquals(store.count(), 1);
        Assert.assertEquals(store.findByDocId("book:1").getTitle(), "新标题");
    }

    @Test
    public void delete生效且重复删除不抛异常() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsert(doc("book:1"));

        store.delete("book:1");
        store.delete("book:1");

        Assert.assertEquals(store.count(), 0);
        Assert.assertNull(store.findByDocId("book:1"));
    }

    @Test
    public void deleteAll清空全部文档() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        store.upsert(doc("book:1"));
        store.upsert(doc("book:2"));

        store.deleteAll();

        Assert.assertEquals(store.count(), 0);
        Assert.assertTrue(store.loadAll().isEmpty());
    }

    @Test
    public void loadAll返回全部已写入的文档() {
        InMemoryVectorStore store = new InMemoryVectorStore();

        store.upsert(doc("book:1"));
        store.upsert(doc("class:2"));

        Assert.assertEquals(store.loadAll().size(), 2);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void dim与向量长度不符时拒绝写入() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        RagDocument d = doc("book:1");
        d.setDim(1024);

        store.upsert(d);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void embedding为null时拒绝写入() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        RagDocument d = doc("book:1");
        d.setEmbedding(null);

        store.upsert(d);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void docId为空时拒绝写入() {
        InMemoryVectorStore store = new InMemoryVectorStore();
        RagDocument d = doc("book:1");
        d.setDocId("");

        store.upsert(d);
    }

    private RagDocument doc(String docId) {
        RagDocument d = new RagDocument();
        d.setDocId(docId);
        d.setDocType(docId.startsWith("class") ? "class" : "book");
        d.setSourceId(1L);
        d.setTitle("标题");
        d.setContent("正文");
        d.setPayload("{}");
        d.setEmbedding(new double[]{1.0, 0.0});
        d.setDim(2);
        d.setModel("embedding-3");
        d.setContentHash("hash");
        return d;
    }
}
