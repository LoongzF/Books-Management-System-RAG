<%--
  读者端首页（我的图书馆）。

  改版说明（本次重构）：
    1. 原页面**只有导航、正文一片空白**。现在补上：图片主视觉 + 馆藏概览 + 快捷入口 +
       馆藏速览，读者一进来就知道馆里有什么、该往哪走。
    2. 背景图 static/images/R-C.jpg（用户提供）通过 --hero-img 内联传入，
       与 neo-brutalism.css 里的 .neo-hero 配合，换图不必改样式表。
    3. 导航已由横向 navbar 改为左侧 sidebar.jspf；本页不必处理让位，
       body.neo 的 padding-left 由样式表负责。

  数据来源：LoginController.toReaderMain 注入的 totalBooks / onShelfBooks /
  lentOutBooks / recentBooks。该控制器里的 bookService 是**可选依赖**
  （@Autowired(required = false)），取不到时下面这些 EL 渲染为空，
  c:if 会跳过整块，页面其余部分照常显示，不会 500。
--%>
<%@ page contentType="text/html;charset=UTF-8" language="java" %>
<%@taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<html>
<head>
    <title>${readercard.name}的图书馆</title>
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <link rel="stylesheet" href="css/bootstrap.min.css">
    <%-- 界面皮肤：基础皮肤在前，主题覆盖在后（同特异性靠顺序决定覆盖） --%>
    <link rel="stylesheet" href="css/neo-brutalism.css?v=2">
    <link rel="stylesheet" href="css/notion-note.css?v=2">
    <script src="js/jquery-3.2.1.js"></script>
    <script src="js/bootstrap.min.js"></script>
    <%-- 风格切换：在 head 内同步把 data-appearance 写到 <html> 上，
         使样式表生效时属性已就位，避免首屏"先粗野后变笔记"的闪烁 --%>
    <script src="js/appearance.js?v=2"></script>
</head>
<body class="neo neo-reader">
<%-- 导航栏（本次重构改为左侧竖版侧边栏）。
     navSide 必须在这里设：侧边栏靠它区分读者端/管理端，缺省即管理端。 --%><c:set var="navSide" value="reader"/><%@ include file="/WEB-INF/jspf/sidebar.jspf" %>

<%-- 主视觉：R-C.jpg 作为背景图。
     路径必须写成**绝对路径** /img/R-C.jpg：--hero-img 是内联自定义属性，
     浏览器按**文档 URL** 解析它，写 'img/R-C.jpg' 会变成 /img/R-C.jpg —— 看着对，
     但一旦页面所在路径带层级就会错。这里用根路径，行为与所在目录无关。
     （对照：样式表内部的相对 url() 是按 CSS 文件位置解析的，两者规则不同。） --%>
<div class="neo-hero" style="--hero-img: url('/img/R-C.jpg')">
    <div class="neo-hero-inner">
        <span class="neo-eyebrow">MY LIBRARY / 我的图书馆</span>
        <h1>你好，${readercard.name}</h1>
        <p>
            从这里开始你的阅读。<c:if test="${not empty totalBooks}">馆内现有藏书 <strong>${totalBooks}</strong> 册，
            其中 <strong>${onShelfBooks}</strong> 册在馆可借。</c:if>
            你可以直接检索书名或作者，也可以让智能问答用自然语言帮你找书。
        </p>
        <div class="neo-hero-actions">
            <a href="reader_querybook.html" class="btn btn-primary">开始找书</a>
            <a href="reader_rag.html" class="btn btn-default">问智能助手</a>
            <a href="mylend.html" class="btn btn-default">我的借还</a>
        </div>
    </div>
</div>

<%-- 馆藏概览：多色印刷色带，压在主视觉下沿 --%>
<c:if test="${not empty totalBooks}">
    <div class="neo-strip neo-strip-raised">
        <div>
            <span>馆藏总量</span>
            <strong>${totalBooks}</strong>
        </div>
        <div>
            <span>在馆可借</span>
            <strong>${onShelfBooks}</strong>
        </div>
        <div>
            <span>已借出</span>
            <strong>${lentOutBooks}</strong>
        </div>
        <div>
            <span>我的借阅</span>
            <strong><a href="mylend.html" style="color:inherit">查看</a></strong>
        </div>
    </div>
</c:if>

<%-- 快捷入口 --%>
<h2 class="neo-section-title">常用功能</h2>
<div class="neo-grid">
    <a class="neo-card" href="reader_querybook.html">
        <span class="neo-card-mark"></span>
        <h3>图书查询</h3>
        <p>按书名、作者或图书号检索馆藏，查看每本书的在馆状态。</p>
    </a>
    <a class="neo-card" href="reader_rag.html">
        <span class="neo-card-mark"></span>
        <h3>智能问答</h3>
        <p>用自然语言提问，例如「有哪些东野圭吾的书」，答案附引用来源。</p>
    </a>
    <a class="neo-card" href="mylend.html">
        <span class="neo-card-mark"></span>
        <h3>我的借还</h3>
        <p>查看当前借阅与历史记录，了解应还日期。</p>
    </a>
    <a class="neo-card" href="reader_info.html">
        <span class="neo-card-mark"></span>
        <h3>个人信息</h3>
        <p>核对与修改联系方式，或前往修改登录密码。</p>
    </a>
</div>

<%-- 馆藏速览：前 6 本 --%>
<c:if test="${not empty recentBooks}">
    <h2 class="neo-section-title">馆藏速览</h2>
    <div class="panel panel-default">
        <div class="panel-body">
            <table class="table table-hover">
                <thead>
                <tr>
                    <th>书名</th>
                    <th>作者</th>
                    <th>出版社</th>
                    <th>状态</th>
                    <th>详情</th>
                </tr>
                </thead>
                <tbody>
                <c:forEach items="${recentBooks}" var="book">
                    <tr>
                        <td><c:out value="${book.name}"></c:out></td>
                        <td><c:out value="${book.author}"></c:out></td>
                        <td><c:out value="${book.publish}"></c:out></td>
                        <td>
                            <c:choose>
                                <c:when test="${book.state==1}"><span class="label label-success">在馆</span></c:when>
                                <c:otherwise><span class="label label-warning">已借出</span></c:otherwise>
                            </c:choose>
                        </td>
                        <td>
                            <a href="readerbookdetail.html?bookId=<c:out value="${book.bookId}"></c:out>">
                                <button type="button" class="btn btn-success btn-xs">查看</button>
                            </a>
                        </td>
                    </tr>
                </c:forEach>
                </tbody>
            </table>
        </div>
    </div>
</c:if>

</body>
</html>
