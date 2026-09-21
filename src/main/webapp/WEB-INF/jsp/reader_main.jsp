<%--
  Created by IntelliJ IDEA.
  User: 君行天下
  Date: 2017/7/30
  Time: 18:52
  To change this template use File | Settings | File Templates.
--%>
<%@ page contentType="text/html;charset=UTF-8" language="java" %>
<html>
<head>
    <title>${readercard.name}的主页</title>
    <link rel="stylesheet" href="css/bootstrap.min.css">
    <script src="js/jquery-3.2.1.js"></script>
    <script src="js/bootstrap.min.js" ></script>
    <style>
        body{
            background-color: rgb(240,242,245);
        }
    </style>
</head>
<body>
<body>
<%-- 导航栏（Task 7 抽取为共享片段，含「智能问答」入口） --%><% pageContext.setAttribute("navSide", "reader"); pageContext.setAttribute("activeMenu", "querybook"); %><%@ include file="/WEB-INF/jspf/navbar.jspf" %>


</body>
</html>
