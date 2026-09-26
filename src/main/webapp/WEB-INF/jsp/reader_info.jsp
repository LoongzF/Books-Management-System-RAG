<%--
  Created by IntelliJ IDEA.
  User: 君行天下
  Date: 2017/7/31
  Time: 11:40
  To change this template use File | Settings | File Templates.
--%>
<%@ page contentType="text/html;charset=UTF-8" language="java" %>
<%@taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<html>
<head>
    <title>${readercard.name}的主页</title>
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
    <style>
        body{
            background-color: rgb(240,242,245);
        }
    </style>
</head>
<body class="neo neo-reader">
<%-- 导航栏（Task 7 抽取为共享片段，含「智能问答」入口） --%><c:set var="navSide" value="reader"/><c:set var="activeMenu" value="info"/><%@ include file="/WEB-INF/jspf/sidebar.jspf" %>
<c:if test="${!empty succ}">
    <div class="alert alert-success alert-dismissable">
        <button type="button" class="close" data-dismiss="alert"
                aria-hidden="true">
            &times;
        </button>
            ${succ}
    </div>
</c:if>
<c:if test="${!empty error}">
    <div class="alert alert-danger alert-dismissable">
        <button type="button" class="close" data-dismiss="alert"
                aria-hidden="true">
            &times;
        </button>
            ${error}
    </div>
</c:if>
<div class="col-xs-5 col-md-offset-3">
    <div class="panel panel-default">
        <div class="panel-heading">
            <h3 class="panel-title">
                我的信息
            </h3>
        </div>
        <div class="panel-body">
            <table class="table table-hover">
                <tr>
                    <th width="20%">读者证号</th>
                    <td>${readerinfo.readerId}</td>
                </tr>
                <tr>
                    <th>姓名</th>
                    <td>${readerinfo.name}</td>
                </tr>
                <tr>
                    <th>性别</th>
                    <td>${readerinfo.sex}</td>
                </tr>
                <tr>
                    <th>生日</th>
                    <td>${readerinfo.birth}</td>
                </tr>
                <tr>
                    <th>地址</th>
                    <td>${readerinfo.address}</td>
                </tr>
                <tr>
                    <th>电话</th>
                    <td>${readerinfo.telcode}</td>
                </tr>
                </tbody>
            </table>
        </div>
        <a class="btn btn-success btn-sm" href="reader_info_edit.html" role="button">修改</a>
    </div>
</div>


</body>
</html>
