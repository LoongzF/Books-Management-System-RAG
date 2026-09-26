<%--
  读者端图书查询页。

  搜索框位置是**状态相关**的（本次改动）：
    · 空白态 —— 从没检索过、也没有历史：搜索框竖直居中，页面不空荡；
    · 上方态 —— 有结果、有错误、或已有历史：搜索框贴到内容区顶部，把空间让给结果。
  判据只有一处：body 上的 neo-query-top 类。布局全在 CSS 里，
  因此"什么时候居中"这件事不需要在多个地方重复判断。
--%>
<%@ page contentType="text/html;charset=UTF-8" language="java" %>
<%@taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<html>
<head>
    <title>图书查询</title>
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <link rel="stylesheet" href="css/bootstrap.min.css">
    <%-- 界面皮肤：基础皮肤在前，主题覆盖在后（同特异性靠顺序决定覆盖） --%>
    <link rel="stylesheet" href="css/neo-brutalism.css?v=2">
    <link rel="stylesheet" href="css/notion-note.css?v=2">
    <script src="js/jquery-3.2.1.js"></script>
    <script src="js/bootstrap.min.js" ></script>
    <%-- 风格切换：在 head 内同步把 data-appearance 写到 <html> 上，
         使样式表生效时属性已就位，避免首屏"先粗野后变笔记"的闪烁 --%>
    <script src="js/appearance.js?v=2"></script>
</head>
<body class="neo neo-reader ${(empty books && empty error && empty newQuery && empty sessionScope.readerQueryHistory) ? 'neo-query-empty' : 'neo-query-top'}">

<%-- 导航栏（本次重构改为左侧竖版侧边栏） --%><c:set var="navSide" value="reader"/><c:set var="activeMenu" value="querybook"/><%@ include file="/WEB-INF/jspf/sidebar.jspf" %>

<div class="neo-search-stage">
    <div class="neo-search-wrap">
        <span class="neo-eyebrow">SEARCH / 馆藏检索</span>
        <h1 class="neo-search-title">找一本书</h1>
        <p class="neo-search-hint">输入书名、作者或图书号，例如「东野圭吾」「人类简史」。</p>
        <form method="post" action="reader_querybook_do.html" class="form-inline" id="searchform">
            <div class="input-group">
                <input type="text" placeholder="输入图书号或图书名" class="form-control" id="search" name="searchWord">
                <span class="input-group-btn">
                    <input type="submit" value="搜索" class="btn btn-primary">
                </span>
            </div>
        </form>

        <%-- 查询历史：点一下即可重搜。只在有过检索后出现。 --%>
        <c:if test="${not empty sessionScope.readerQueryHistory}">
            <div class="neo-history">
                <span class="neo-history-label">历史查询</span>
                <div class="neo-history-items">
                    <c:forEach items="${sessionScope.readerQueryHistory}" var="q">
                        <form method="post" action="reader_querybook_do.html" class="neo-history-form">
                            <input type="hidden" name="searchWord" value="<c:out value='${q}'/>">
                            <button type="submit" class="neo-chip"><c:out value="${q}"></c:out></button>
                        </form>
                    </c:forEach>
                </div>
            </div>
        </c:if>
    </div>
</div>

<c:if test="${not empty succ}">
    <div class="alert alert-success alert-dismissable">
        <button type="button" class="close" data-dismiss="alert" aria-hidden="true">&times;</button>
        ${succ}
    </div>
</c:if>
<c:if test="${not empty error}">
    <div class="alert alert-danger alert-dismissable">
        <button type="button" class="close" data-dismiss="alert" aria-hidden="true">&times;</button>
        ${error}
    </div>
</c:if>

<c:if test="${not empty books}">
    <div class="panel panel-default">
        <div class="panel-heading">
            <h3 class="panel-title">
                查询结果：
            </h3>
        </div>
        <div class="panel-body">
            <table class="table table-hover">
                <thead>
                <tr>
                    <th>书名</th>
                    <th>作者</th>
                    <th>出版社</th>
                    <th>ISBN</th>
                    <th>价格</th>
                    <th>状态</th>
                    <th>详情</th>
                </tr>
                </thead>
                <tbody>
                <c:forEach items="${books}" var="book">
                    <tr>
                        <td><c:out value="${book.name}"></c:out></td>
                        <td><c:out value="${book.author}"></c:out></td>
                        <td><c:out value="${book.publish}"></c:out></td>
                        <td><c:out value="${book.isbn}"></c:out></td>
                        <td><c:out value="${book.price}"></c:out></td>
                        <c:if test="${book.state==1}">
                            <td><span class="label label-success">在馆</span></td>
                        </c:if>
                        <c:if test="${book.state==0}">
                            <td><span class="label label-warning">已借出</span></td>
                        </c:if>
                        <td><a href="readerbookdetail.html?bookId=<c:out value="${book.bookId}"></c:out>"><button type="button" class="btn btn-success btn-xs">详情</button></a></td>
                    </tr>
                </c:forEach>
                </tbody>
            </table>
        </div>
    </div>
</c:if>

<script>
    $("#searchform").submit(function () {
        if ($("#search").val() === '') {
            alert("请输入关键字");
            return false;
        }
    });
</script>

</body>
</html>
